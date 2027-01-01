package com.mobiinfer.demo.market

import com.mobiinfer.demo.RuntimeBackend
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class MarketRule {
    INVALID_FIELD,
    F1_FORMAT,
    F2_ARCHITECTURE,
    F3_FILES,
    F4_QUANT,
    F5_LICENSE,
    F6_PURPOSE,
}

data class MarketRejection(
    val id: String,
    val title: String,
    val rule: MarketRule,
    val detail: String,
)

data class MarketParseResult(
    val schema: Int = 1,
    val updatedAt: String? = null,
    val entries: List<MarketEntry> = emptyList(),
    val rejections: List<MarketRejection> = emptyList(),
)

/**
 * Parses the shared market index schema and applies the six ingestion hard
 * filters (F1-F6). Anything rejected here never reaches the market page, so
 * the UI only has to deal with plausible candidates.
 */
object MarketIndexParser {
    const val SCHEMA_VERSION = 1

    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
    private val QUANT_REGEX = Regex(
        "(?i)^(?:UD-)?(?:IQ\\d+(?:_[A-Z0-9]+)*|Q\\d+(?:_K(?:_[A-Z0-9]+)?|_\\d+(?:_\\d+)?)?|" +
            "BF16|F16|F32|FP16|FP32|MXFP4|TQ\\d+_\\d+)$"
    )
    private val PARAMS_REGEX = Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*([bB])")
    private val MAIN_FILE_REGEX = Regex("(?i)(?:^|[/_-])(lora|adapter)(?:[/_.-]|$)")
    private val DISALLOWED_TAGS = setOf(
        "embedding", "feature-extraction", "sentence-similarity", "reranker", "rerank",
        "text-classification", "image-classification", "zero-shot-classification",
        "token-classification", "ocr", "automatic-speech-recognition",
    )
    private val ALLOWED_IMAGE_SUFFIXES = setOf(".gguf", ".safetensors", ".bin", ".json")
    private val REJECTED_SUFFIXES = setOf(".onnx", ".pt", ".pth", ".mlx", ".ckpt")

    fun parse(json: String): MarketParseResult {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            return MarketParseResult(rejections = listOf(
                MarketRejection("", "", MarketRule.INVALID_FIELD, "Malformed JSON: ${e.message}")
            ))
        }
        val schema = root.optInt("schema", SCHEMA_VERSION)
        val updatedAt = root.optString("updatedAt").takeIf { it.isNotBlank() && it != "null" }
        val models = root.optJSONArray("models") ?: JSONArray()
        val entries = ArrayList<MarketEntry>(models.length())
        val rejections = ArrayList<MarketRejection>()
        val seenIds = HashSet<String>()
        for (i in 0 until models.length()) {
            val obj = models.optJSONObject(i)
            if (obj == null) {
                rejections += MarketRejection("", "", MarketRule.INVALID_FIELD, "models[$i] is not an object")
                continue
            }
            val rawId = obj.optString("id")
            val rawTitle = obj.optString("title")
            val (entry, rejection) = parseEntry(obj)
            when {
                rejection != null -> rejections += rejection
                entry != null && !seenIds.add(entry.id) ->
                    rejections += MarketRejection(entry.id, entry.title, MarketRule.INVALID_FIELD, "Duplicate id")
                entry != null -> entries += entry
                else -> rejections += MarketRejection(rawId, rawTitle, MarketRule.INVALID_FIELD, "Unparseable entry")
            }
        }
        return MarketParseResult(schema, updatedAt, entries, rejections)
    }

    fun parseEntry(obj: JSONObject): Pair<MarketEntry?, MarketRejection?> {
        val id = obj.optString("id").trim()
        val title = obj.optString("title").trim()
        fun reject(rule: MarketRule, detail: String): Pair<MarketEntry?, MarketRejection?> =
            null to MarketRejection(id, title, rule, detail)

        if (!ID_REGEX.matches(id)) return reject(MarketRule.INVALID_FIELD, "Invalid id '$id'")
        if (title.isBlank()) return reject(MarketRule.INVALID_FIELD, "Missing title")

        val type = parseType(obj.optString("type")) ?: return reject(MarketRule.INVALID_FIELD, "Unknown type")
        val format = parseFormat(obj.optString("format")) ?: return reject(MarketRule.INVALID_FIELD, "Unknown format")
        if (!typeMatchesFormat(type, format)) {
            return reject(MarketRule.F1_FORMAT, "type=$type does not match format=$format")
        }

        val architecture = obj.optString("architecture").trim().lowercase()
        val family = obj.optString("family").trim().ifBlank { architecture }
        val paramsBillion = parseParams(obj.opt("params"))
            ?: return reject(MarketRule.INVALID_FIELD, "Missing or invalid params")
        val quant = normalizeQuant(obj.optString("quant"))
        val contextDefault = obj.optInt("contextDefault", 4096).coerceAtLeast(512)
        val contextMax = obj.optInt("contextMax", contextDefault).coerceAtLeast(contextDefault)

        val files = parseFiles(obj.optJSONArray("files"))
        val source = parseSource(obj.opt("source"))
        val tags = obj.optJSONArray("tags")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
        }.orEmpty()

        val entry = MarketEntry(
            id = id,
            title = title,
            family = family,
            architecture = architecture,
            type = type,
            format = format,
            paramsBillion = paramsBillion,
            quant = quant,
            backendHints = parseBackends(obj.optJSONArray("backendHints"), format),
            files = files,
            source = source,
            contextDefault = contextDefault,
            contextMax = contextMax,
            multimodal = obj.optBoolean("multimodal", false) || type == MarketModelType.MULTIMODAL,
            thinking = obj.optBoolean("thinking", false),
            license = obj.optString("license").trim(),
            verifiedBy = obj.optString("verifiedBy", "community").trim().ifBlank { "community" },
            probedAt = obj.optString("probedAt").takeIf { it.isNotBlank() && it != "null" },
            notes = obj.optString("notes").takeIf { it.isNotBlank() && it != "null" },
            hfDownloads = obj.optJSONObject("hf")?.let { hf ->
                if (hf.has("downloads")) hf.optLong("downloads") else null
            },
            hfLikes = obj.optJSONObject("hf")?.let { hf ->
                if (hf.has("likes")) hf.optLong("likes") else null
            },
            hfLastModified = obj.optJSONObject("hf")?.optString("lastModified")
                ?.takeIf { it.isNotBlank() && it != "null" },
            builtinModelId = obj.optString("builtinModelId").takeIf { it.isNotBlank() && it != "null" },
            tags = tags,
            minRamGb = obj.optDouble("minRamGb", Double.NaN).takeIf { it.isFinite() && it > 0.0 },
            minFreeStorageGb = obj.optDouble("minFreeStorageGb", Double.NaN).takeIf { it.isFinite() && it > 0.0 },
        )
        val rejection = validate(entry)
        return if (rejection == null) entry to null else null to rejection
    }

    /** Applies F1-F6 to an already constructed entry (also used for probed entries). */
    fun validate(entry: MarketEntry): MarketRejection? {
        fun reject(rule: MarketRule, detail: String) = MarketRejection(entry.id, entry.title, rule, detail)

        // F1: format / type / file suffix consistency.
        if (!typeMatchesFormat(entry.type, entry.format)) {
            return reject(MarketRule.F1_FORMAT, "type=${entry.type} format=${entry.format}")
        }
        for (file in entry.files) {
            val lower = file.path.lowercase()
            if (REJECTED_SUFFIXES.any { lower.endsWith(it) }) {
                return reject(MarketRule.F1_FORMAT, "Unsupported weight format: ${file.path}")
            }
            when (entry.format) {
                MarketFormat.GGUF -> if (!lower.endsWith(".gguf")) {
                    return reject(MarketRule.F1_FORMAT, "GGUF entry contains non-GGUF file: ${file.path}")
                }
                MarketFormat.TILED_MOE -> if (!lower.endsWith(".gguf") && !lower.endsWith(".bin") &&
                    !lower.endsWith(".json") && !file.path.equals("SHA256SUMS", ignoreCase = true)
                ) {
                    return reject(MarketRule.F1_FORMAT, "Tiled entry contains unexpected file: ${file.path}")
                }
                MarketFormat.TTS -> if (!lower.endsWith(".gguf")) {
                    return reject(MarketRule.F1_FORMAT, "TTS entry contains non-GGUF file: ${file.path}")
                }
                MarketFormat.IMAGE, MarketFormat.VIDEO -> if (!file.optional &&
                    ALLOWED_IMAGE_SUFFIXES.none { lower.endsWith(it) }
                ) {
                    return reject(MarketRule.F1_FORMAT, "Diffusion entry contains unsupported file: ${file.path}")
                }
            }
        }

        // F2: architecture must be known to the engine (text / MoE weights only;
        // diffusion, TTS and video bundles use their own loaders).
        if (entry.isTextLike && !MarketArchitectures.isSupported(entry.architecture)) {
            return reject(MarketRule.F2_ARCHITECTURE, "Unsupported architecture '${entry.architecture}'")
        }

        // F3: complete, loadable weights.
        if (entry.files.isEmpty()) return reject(MarketRule.F3_FILES, "No files declared")
        if (entry.files.any { isUnsafePath(it.path) }) {
            return reject(MarketRule.F3_FILES, "Unsafe file path")
        }
        val mainFiles = entry.files.filter { it.role == MarketFileRole.MAIN }
        if (mainFiles.isEmpty()) return reject(MarketRule.F3_FILES, "No main weight file")
        if (mainFiles.sumOf { it.bytes } <= 0L) return reject(MarketRule.F3_FILES, "Main weight file has no size")
        if (mainFiles.any { MAIN_FILE_REGEX.containsMatchIn(it.path) }) {
            return reject(MarketRule.F3_FILES, "Adapter/LoRA weights are not standalone models")
        }
        if (entry.isTextLike && entry.source.hfRepo.isNullOrBlank() && entry.source.msRepo.isNullOrBlank() &&
            entry.builtinModelId.isNullOrBlank()
        ) {
            return reject(MarketRule.F3_FILES, "No download source declared")
        }

        // F4: recognizable quant and plausible size for the declared parameter count.
        if (entry.isTextLike) {
            if (!QUANT_REGEX.matches(entry.quant)) {
                return reject(MarketRule.F4_QUANT, "Unrecognized quant '${entry.quant}'")
            }
            if (entry.paramsBillion <= 0.0 || entry.paramsBillion > 2000.0) {
                return reject(MarketRule.F4_QUANT, "Implausible parameter count ${entry.paramsBillion}B")
            }
            val bytesPerParam = entry.totalBytes.toDouble() / (entry.paramsBillion * 1_000_000_000.0)
            if (bytesPerParam !in 0.15..3.5) {
                return reject(
                    MarketRule.F4_QUANT,
                    "Size ${MarketFormatting.bytes(entry.totalBytes)} does not match ${entry.quant} at ${entry.paramsBillion}B",
                )
            }
        }

        // F5: explicit license.
        if (entry.license.isBlank()) return reject(MarketRule.F5_LICENSE, "Missing license")

        // F6: generative models only.
        if (entry.isTextLike && !MarketArchitectures.isGenerative(entry.architecture)) {
            return reject(MarketRule.F6_PURPOSE, "Non-generative architecture '${entry.architecture}'")
        }
        val loweredTags = entry.tags.map { it.lowercase() }
        if (loweredTags.any { tag -> DISALLOWED_TAGS.any { tag == it || tag.startsWith("$it:") } }) {
            return reject(MarketRule.F6_PURPOSE, "Tagged as non-generative: ${entry.tags}")
        }
        return null
    }

    fun encode(entries: List<MarketEntry>, updatedAt: String): String {
        val root = JSONObject()
            .put("schema", SCHEMA_VERSION)
            .put("updatedAt", updatedAt)
            .put("models", JSONArray().also { arr -> entries.forEach { arr.put(toJson(it)) } })
        return root.toString()
    }

    fun toJson(entry: MarketEntry): JSONObject {
        val obj = JSONObject()
            .put("id", entry.id)
            .put("title", entry.title)
            .put("family", entry.family)
            .put("architecture", entry.architecture)
            .put("type", typeWire(entry.type))
            .put("format", formatWire(entry.format))
            .put("params", "${trimDouble(entry.paramsBillion)}B")
            .put("quant", entry.quant)
            .put("backendHints", JSONArray().also { arr ->
                entry.backendHints.forEach { arr.put(backendWire(it)) }
            })
            .put("contextDefault", entry.contextDefault)
            .put("contextMax", entry.contextMax)
            .put("multimodal", entry.multimodal)
            .put("thinking", entry.thinking)
            .put("files", JSONArray().also { arr ->
                entry.files.forEach { file ->
                    arr.put(JSONObject()
                        .put("path", file.path)
                        .put("bytes", file.bytes)
                        .put("role", file.role.name.lowercase())
                        .put("optional", file.optional)
                        .also { f -> file.sha256?.let { f.put("sha256", it) } }
                        .also { f -> if (file.remotePath != file.path) f.put("remotePath", file.remotePath) })
                }
            })
            .put("source", JSONObject().also { src ->
                entry.source.hfRepo?.let { src.put("hfRepo", it) }
                entry.source.msRepo?.let { src.put("msRepo", it) }
                src.put("branch", entry.source.branch)
            })
            .put("license", entry.license)
            .put("verifiedBy", entry.verifiedBy)
        entry.probedAt?.let { obj.put("probedAt", it) }
        entry.notes?.let { obj.put("notes", it) }
        entry.builtinModelId?.let { obj.put("builtinModelId", it) }
        entry.minRamGb?.let { obj.put("minRamGb", it) }
        entry.minFreeStorageGb?.let { obj.put("minFreeStorageGb", it) }
        if (entry.tags.isNotEmpty()) obj.put("tags", JSONArray().also { arr -> entry.tags.forEach { arr.put(it) } })
        if (entry.hfDownloads != null || entry.hfLikes != null || entry.hfLastModified != null) {
            obj.put("hf", JSONObject().also { hf ->
                entry.hfDownloads?.let { hf.put("downloads", it) }
                entry.hfLikes?.let { hf.put("likes", it) }
                entry.hfLastModified?.let { hf.put("lastModified", it) }
            })
        }
        return obj
    }

    fun parseType(raw: String): MarketModelType? = when (raw.trim().lowercase()) {
        "text" -> MarketModelType.TEXT
        "multimodal", "vision", "vlm" -> MarketModelType.MULTIMODAL
        "moe" -> MarketModelType.MOE
        "image" -> MarketModelType.IMAGE
        "tts" -> MarketModelType.TTS
        "video" -> MarketModelType.VIDEO
        else -> null
    }

    fun parseFormat(raw: String): MarketFormat? = when (raw.trim().lowercase()) {
        "gguf" -> MarketFormat.GGUF
        "tiled-moe", "tiled_moe", "tiled" -> MarketFormat.TILED_MOE
        "image" -> MarketFormat.IMAGE
        "tts" -> MarketFormat.TTS
        "video" -> MarketFormat.VIDEO
        else -> null
    }

    fun parseBackend(raw: String): RuntimeBackend? = when (raw.trim().uppercase()) {
        "NPU", "NPU_HEXAGON", "HEXAGON", "HTP" -> RuntimeBackend.NPU_HEXAGON
        "GPU", "GPU_VULKAN", "VULKAN" -> RuntimeBackend.GPU_VULKAN
        "CPU" -> RuntimeBackend.CPU
        else -> null
    }

    fun typeWire(type: MarketModelType): String = type.name.lowercase()
    fun formatWire(format: MarketFormat): String = format.name.lowercase().replace('_', '-')
    fun backendWire(backend: RuntimeBackend): String = when (backend) {
        RuntimeBackend.NPU_HEXAGON -> "NPU"
        RuntimeBackend.GPU_VULKAN -> "GPU"
        RuntimeBackend.CPU -> "CPU"
    }

    private fun typeMatchesFormat(type: MarketModelType, format: MarketFormat): Boolean = when (format) {
        MarketFormat.GGUF, MarketFormat.TILED_MOE ->
            type == MarketModelType.TEXT || type == MarketModelType.MULTIMODAL || type == MarketModelType.MOE
        MarketFormat.IMAGE -> type == MarketModelType.IMAGE
        MarketFormat.TTS -> type == MarketModelType.TTS
        MarketFormat.VIDEO -> type == MarketModelType.VIDEO
    }

    private fun parseParams(raw: Any?): Double? = when (raw) {
        null -> null
        is Number -> raw.toDouble().takeIf { it.isFinite() && it > 0.0 }
        is String -> {
            PARAMS_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                ?: raw.trim().toDoubleOrNull()
        }
        else -> null
    }?.takeIf { it > 0.0 }

    private fun normalizeQuant(raw: String): String =
        raw.trim().uppercase().replace('-', '_')

    private fun parseFiles(array: JSONArray?): List<MarketFile> {
        if (array == null) return emptyList()
        val result = ArrayList<MarketFile>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val path = obj.optString("path").trim()
            if (path.isBlank()) continue
            val role = when (obj.optString("role").lowercase()) {
                "projector", "mmproj" -> MarketFileRole.PROJECTOR
                "draft" -> MarketFileRole.DRAFT
                "expert" -> MarketFileRole.EXPERT
                "extra" -> MarketFileRole.EXTRA
                else -> MarketFileRole.MAIN
            }
            result += MarketFile(
                path = path,
                bytes = obj.optLong("bytes", 0L).coerceAtLeast(0L),
                sha256 = obj.optString("sha256").takeIf { it.isNotBlank() && it != "null" },
                optional = obj.optBoolean("optional", false),
                role = role,
                remotePath = obj.optString("remotePath").takeIf { it.isNotBlank() && it != "null" } ?: path,
            )
        }
        return result
    }

    private fun parseSource(raw: Any?): MarketSource = when (raw) {
        is JSONObject -> MarketSource(
            hfRepo = raw.optString("hfRepo").takeIf { it.isNotBlank() && it != "null" },
            msRepo = raw.optString("msRepo").takeIf { it.isNotBlank() && it != "null" },
            branch = raw.optString("branch", "main").ifBlank { "main" },
        )
        is String -> MarketSource(hfRepo = raw.takeIf { it.isNotBlank() })
        else -> MarketSource()
    }

    private fun parseBackends(array: JSONArray?, format: MarketFormat): Set<RuntimeBackend> {
        val declared = array?.let { arr ->
            (0 until arr.length()).mapNotNull { parseBackend(arr.optString(it)) }.toSet()
        }.orEmpty()
        if (declared.isNotEmpty()) return declared
        return when (format) {
            MarketFormat.GGUF -> setOf(RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU)
            MarketFormat.TTS -> setOf(RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU)
            MarketFormat.TILED_MOE, MarketFormat.IMAGE, MarketFormat.VIDEO -> setOf(RuntimeBackend.NPU_HEXAGON)
        }
    }

    private fun isUnsafePath(path: String): Boolean {
        if (path.startsWith("/") || path.startsWith("\\") || path.contains("..") || path.contains('\\')) return true
        if (path.length > 512) return true
        return path.split('/').any { it.isBlank() }
    }

    private fun trimDouble(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString()
        else String.format(java.util.Locale.US, "%.1f", value)
}
