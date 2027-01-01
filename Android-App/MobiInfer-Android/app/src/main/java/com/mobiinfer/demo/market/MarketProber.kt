package com.mobiinfer.demo.market

import com.mobiinfer.demo.GgufMetadataReader
import com.mobiinfer.demo.RuntimeBackend
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt

/** Minimal HTTP response shape the prober needs. */
data class MarketHttpResponse(
    val code: Int,
    val body: ByteArray = ByteArray(0),
    val etag: String? = null,
) {
    val isSuccess: Boolean get() = code in 200..299
}

interface MarketHttpTransport {
    suspend fun request(url: String, headers: Map<String, String> = emptyMap()): MarketHttpResponse
}

data class MarketProbeOutcome(
    val entries: List<MarketEntry>,
    val requestsUsed: Int,
    val skipped: List<String> = emptyList(),
)

/**
 * Discovers popular GGUF repositories on HuggingFace and confirms their
 * architecture by reading only the first [rangeBytes] of the GGUF header with
 * an HTTP Range request. Every request counts against [maxRequests] so a
 * background refresh has a hard upper bound on network and battery cost.
 */
class MarketProber(
    private val transport: MarketHttpTransport,
    private val maxRequests: Int = 24,
    private val pageSize: Int = 30,
    private val maxPages: Int = 2,
    private val maxRepos: Int = 8,
    private val rangeBytes: Int = 2 * 1024 * 1024,
) {
    private class BudgetExceeded : Exception()

    private class Budget(private var remaining: Int) {
        fun take(): Boolean {
            if (remaining <= 0) return false
            remaining--
            return true
        }
        val left: Int get() = remaining
    }

    suspend fun discover(existingRepos: Set<String>, nowIso: String): MarketProbeOutcome {
        val budget = Budget(maxRequests)
        val entries = ArrayList<MarketEntry>()
        val skipped = ArrayList<String>()
        val seen = existingRepos.mapTo(HashSet()) { it.lowercase() }
        val candidates = ArrayList<Candidate>()

        try {
            for (page in 0 until maxPages) {
                if (candidates.size >= maxRepos || !budget.take()) break
                val url = "$HF_API/models?filter=gguf&sort=downloads&direction=-1" +
                    "&limit=$pageSize&skip=${page * pageSize}"
                val response = transport.request(url)
                if (!response.isSuccess) break
                val array = parseArray(response.body) ?: break
                var added = 0
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val repo = obj.optString("id").ifBlank { obj.optString("modelId") }
                    if (repo.isBlank() || !seen.add(repo.lowercase())) continue
                    val tags = stringList(obj.optJSONArray("tags"))
                    if (isExcludedRepo(repo, tags)) continue
                    candidates += Candidate(
                        repo = repo,
                        downloads = obj.optLong("downloads", 0L),
                        likes = obj.optLong("likes", 0L),
                        lastModified = obj.optString("lastModified").takeIf { it.isNotBlank() },
                        tags = tags,
                    )
                    added++
                    if (candidates.size >= maxRepos) break
                }
                if (added == 0) break
            }

            for (candidate in candidates) {
                if (budget.left < 2) break
                val entry = probeCandidate(candidate, budget, nowIso, skipped) ?: continue
                entries += entry
            }
        } catch (_: BudgetExceeded) {
            // Return whatever was confirmed before the budget ran out.
        }
        return MarketProbeOutcome(entries, maxRequests - budget.left, skipped)
    }

    /**
     * User-initiated search: queries the HuggingFace model API with [query],
     * then runs every candidate through the exact same probe + filter pipeline
     * as background discovery. Returns only entries that passed all checks;
     * rejected repositories are listed in [MarketProbeOutcome.skipped].
     */
    suspend fun search(query: String, nowIso: String, maxResults: Int = 6): MarketProbeOutcome {
        val trimmed = query.trim()
        if (trimmed.length < 2) return MarketProbeOutcome(emptyList(), 0)
        val budget = Budget(maxRequests)
        val entries = ArrayList<MarketEntry>()
        val skipped = ArrayList<String>()
        val candidates = ArrayList<Candidate>()
        try {
            if (!budget.take()) return MarketProbeOutcome(emptyList(), 0)
            val url = "$HF_API/models?search=${percentEncode(trimmed)}&filter=gguf" +
                "&sort=downloads&direction=-1&limit=$maxResults"
            val response = transport.request(url)
            if (!response.isSuccess) return MarketProbeOutcome(emptyList(), 1)
            val array = parseArray(response.body) ?: return MarketProbeOutcome(emptyList(), 1)
            val seen = HashSet<String>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val repo = obj.optString("id").ifBlank { obj.optString("modelId") }
                if (repo.isBlank() || !seen.add(repo.lowercase())) continue
                val tags = stringList(obj.optJSONArray("tags"))
                if (isExcludedRepo(repo, tags)) {
                    skipped += repo
                    continue
                }
                candidates += Candidate(
                    repo = repo,
                    downloads = obj.optLong("downloads", 0L),
                    likes = obj.optLong("likes", 0L),
                    lastModified = obj.optString("lastModified").takeIf { it.isNotBlank() },
                    tags = tags,
                )
                if (candidates.size >= maxResults) break
            }
            for (candidate in candidates) {
                if (budget.left < 2) break
                val entry = probeCandidate(candidate, budget, nowIso, skipped) ?: continue
                entries += entry
            }
        } catch (_: BudgetExceeded) {
            // Return whatever was confirmed before the budget ran out.
        }
        return MarketProbeOutcome(entries, maxRequests - budget.left, skipped)
    }

    private suspend fun probeCandidate(
        candidate: Candidate,
        budget: Budget,
        nowIso: String,
        skipped: MutableList<String>,
    ): MarketEntry? {
        if (!budget.take()) throw BudgetExceeded()
        val detailUrl = "$HF_API/models/${encodeRepo(candidate.repo)}?blobs=true"
        val detailResponse = transport.request(detailUrl)
        if (!detailResponse.isSuccess) {
            skipped += candidate.repo
            return null
        }
        val detail = try {
            JSONObject(String(detailResponse.body, Charsets.UTF_8))
        } catch (_: JSONException) {
            skipped += candidate.repo
            return null
        }
        val files = selectFiles(detail.optJSONArray("siblings")) ?: run {
            skipped += candidate.repo
            return null
        }
        val main = files.main
        val mainName = main.first().name
        if (!budget.take()) throw BudgetExceeded()
        val rangeResponse = transport.request(
            "$HF_RESOLVE/${encodeRepo(candidate.repo)}/resolve/main/${encodePath(mainName)}",
            mapOf("Range" to "bytes=0-${rangeBytes - 1}"),
        )
        if (!rangeResponse.isSuccess || rangeResponse.body.isEmpty()) {
            skipped += candidate.repo
            return null
        }
        val metadata = GgufMetadataReader.readLenient(ByteArrayInputStream(rangeResponse.body))
        val architecture = metadata?.architecture?.lowercase()
        if (architecture.isNullOrBlank() || !MarketArchitectures.isGenerative(architecture)) {
            skipped += candidate.repo
            return null
        }
        val quant = extractQuant(mainName)
            ?: metadata?.fileType?.let { FILE_TYPE_QUANT[it] }
            ?: run {
                skipped += candidate.repo
                return null
            }
        val totalMainBytes = main.sumOf { it.size }
        val paramsBillion = estimateParams(totalMainBytes, quant)
        val license = licenseOf(detail, candidate.tags)
        if (license.isNullOrBlank()) {
            skipped += candidate.repo
            return null
        }
        val hasProjector = files.projector.isNotEmpty()
        val isMoe = architecture.contains("moe") || architecture == "qwen3next" ||
            architecture == "gpt-oss" || architecture == "minimax-m2"
        val type = when {
            hasProjector || candidate.tags.any { it.equals("image-text-to-text", true) } ->
                MarketModelType.MULTIMODAL
            isMoe -> MarketModelType.MOE
            else -> MarketModelType.TEXT
        }
        val contextLength = metadata?.contextLength?.takeIf { it in 512..4_194_304 }
        val contextMax = contextLength ?: 32_768
        val contextDefault = minOf(8192, contextMax)

        val marketFiles = ArrayList<MarketFile>()
        main.forEach { file ->
            marketFiles += MarketFile(
                path = file.name,
                bytes = file.size,
                sha256 = file.sha256,
                role = MarketFileRole.MAIN,
            )
        }
        files.projector.forEach { file ->
            marketFiles += MarketFile(
                path = file.name,
                bytes = file.size,
                sha256 = file.sha256,
                optional = true,
                role = MarketFileRole.PROJECTOR,
            )
        }
        files.draft.forEach { file ->
            marketFiles += MarketFile(
                path = file.name,
                bytes = file.size,
                sha256 = file.sha256,
                optional = true,
                role = MarketFileRole.DRAFT,
            )
        }

        val base = candidate.repo.substringAfter('/')
            .replace(Regex("(?i)[-_]gguf$"), "")
            .replace(Regex("(?i)[-_]gguf[-_].*$"), "")
        val id = "hf-" + (candidate.repo.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            .take(44)) + "-" + quant.lowercase().replace('_', '-')
        val entry = MarketEntry(
            id = id,
            title = base.ifBlank { candidate.repo },
            family = architecture,
            architecture = architecture,
            type = type,
            format = MarketFormat.GGUF,
            paramsBillion = paramsBillion,
            quant = quant,
            backendHints = setOf(RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            files = marketFiles,
            source = MarketSource(hfRepo = candidate.repo),
            contextDefault = contextDefault,
            contextMax = contextMax,
            multimodal = hasProjector || type == MarketModelType.MULTIMODAL,
            thinking = metadata?.supportsThinking == true,
            license = license,
            verifiedBy = "community",
            probedAt = nowIso,
            hfDownloads = candidate.downloads,
            hfLikes = candidate.likes,
            hfLastModified = candidate.lastModified,
            tags = candidate.tags,
        )
        val rejection = MarketIndexParser.validate(entry)
        if (rejection != null) {
            skipped += candidate.repo
            return null
        }
        return entry
    }

    private data class Candidate(
        val repo: String,
        val downloads: Long,
        val likes: Long,
        val lastModified: String?,
        val tags: List<String>,
    )

    private data class RemoteFile(val name: String, val size: Long, val sha256: String?)

    private data class SelectedFiles(
        val main: List<RemoteFile>,
        val projector: List<RemoteFile>,
        val draft: List<RemoteFile>,
    )

    private fun selectFiles(siblings: JSONArray?): SelectedFiles? {
        if (siblings == null) return null
        val gguf = ArrayList<RemoteFile>()
        for (i in 0 until siblings.length()) {
            val obj = siblings.optJSONObject(i) ?: continue
            val name = obj.optString("rfilename")
            if (!name.endsWith(".gguf", ignoreCase = true)) continue
            val size = obj.optLong("size", 0L)
            if (size <= 0L) continue
            val lfs = obj.optJSONObject("lfs")
            val sha256 = lfs?.optString("sha256")?.takeIf { it.length == 64 }
            gguf += RemoteFile(name, size, sha256)
        }
        if (gguf.isEmpty()) return null
        val projector = gguf.filter { it.name.substringAfterLast('/').startsWith("mmproj", ignoreCase = true) }
        val draft = gguf.filter { isDraftName(it.name) }
        val weights = gguf.filter { it !in projector && it !in draft }

        val splitGroups = HashMap<String, MutableList<RemoteFile>>()
        val standalone = ArrayList<RemoteFile>()
        for (file in weights) {
            val match = SPLIT_REGEX.matchEntire(file.name)
            if (match != null) {
                splitGroups.getOrPut(match.groupValues[1]) { ArrayList() } += file
            } else {
                standalone += file
            }
        }
        val splitGroup = splitGroups.values.maxByOrNull { group -> group.sumOf { it.size } }
        val main = when {
            splitGroup != null && splitGroup.size >= 2 -> splitGroup.sortedBy { it.name }
            standalone.isNotEmpty() -> listOf(standalone.maxBy { it.size })
            splitGroup != null -> splitGroup.sortedBy { it.name }
            else -> return null
        }
        return SelectedFiles(main, projector, draft)
    }

    private fun isDraftName(name: String): Boolean {
        val base = name.substringAfterLast('/').lowercase()
        return base.startsWith("dspark") || base.startsWith("dflash") || base.contains("-draft")
    }

    private fun isExcludedRepo(repo: String, tags: List<String>): Boolean {
        val lowered = tags.map { it.lowercase() }
        if (lowered.any { it in EXCLUDED_TAGS }) return true
        val name = repo.lowercase()
        return NON_GENERATIVE_NAME_HINTS.any { name.contains(it) }
    }

    private fun licenseOf(detail: JSONObject, tags: List<String>): String? {
        tags.firstOrNull { it.startsWith("license:", ignoreCase = true) }
            ?.substringAfter(':')?.takeIf { it.isNotBlank() }?.let { return it }
        val card = detail.optJSONObject("cardData")
        card?.optString("license")?.takeIf { it.isNotBlank() }?.let { return it }
        val detailTags = stringList(detail.optJSONArray("tags"))
        detailTags.firstOrNull { it.startsWith("license:", ignoreCase = true) }
            ?.substringAfter(':')?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    private fun parseArray(body: ByteArray): JSONArray? = try {
        JSONArray(String(body, Charsets.UTF_8))
    } catch (_: JSONException) {
        null
    }

    private fun stringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i)
            if (value.isNotBlank()) result += value
        }
        return result
    }

    private fun encodeRepo(repo: String): String =
        repo.split('/').joinToString("/") { percentEncode(it) }

    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") { percentEncode(it) }

    private fun percentEncode(segment: String): String = buildString {
        for (byte in segment.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt().toChar()
            if (c.isLetterOrDigit() && c.code < 128 || c in "-._~") {
                append(c)
            } else {
                append('%').append("%02X".format(byte.toInt() and 0xFF))
            }
        }
    }

    companion object {
        const val HF_API = "https://huggingface.co/api"
        const val HF_RESOLVE = "https://huggingface.co"

        private val SPLIT_REGEX = Regex("^(.*)-(\\d{5})-of-(\\d{5})\\.gguf$")
        private val QUANT_REGEX = Regex(
            "(?i)(?:UD[-_])?(IQ\\d+_[A-Z0-9_]+|Q\\d+_K(?:_[A-Z0-9]+)?|Q\\d+_\\d+|BF16|F16|F32|FP16|FP32|MXFP4)"
        )
        private val EXCLUDED_TAGS = setOf(
            "embedding", "feature-extraction", "sentence-similarity", "reranker",
            "text-classification", "image-classification", "token-classification",
            "ocr", "automatic-speech-recognition", "text-to-speech",
        )
        private val NON_GENERATIVE_NAME_HINTS = listOf(
            "embedding", "embed-", "reranker", "bge-", "e5-", "gte-", "nomic-embed",
            "whisper", "ocr", "clip-",
        )

        private val FILE_TYPE_QUANT = mapOf(
            0 to "F32", 1 to "F16", 2 to "F16", 3 to "Q4_0", 4 to "Q4_1", 5 to "Q5_0",
            6 to "Q5_1", 7 to "Q8_0", 8 to "Q5_K_S", 9 to "Q5_K_M", 10 to "Q6_K",
            11 to "IQ2_XXS", 12 to "IQ2_XS", 13 to "Q2_K", 14 to "IQ3_XS", 15 to "IQ3_XXS",
            16 to "IQ1_S", 17 to "IQ4_NL", 18 to "IQ3_S", 19 to "IQ3_M", 20 to "IQ2_S",
            21 to "IQ2_M", 22 to "IQ4_XS", 23 to "IQ1_M", 24 to "BF16",
        )

        fun extractQuant(fileName: String): String? =
            QUANT_REGEX.find(fileName)?.groupValues?.getOrNull(1)?.uppercase()

        fun bytesPerParam(quant: String): Double = when {
            quant.startsWith("Q2") || quant.startsWith("IQ2") || quant.startsWith("TQ2") -> 0.35
            quant.startsWith("Q3") || quant.startsWith("IQ3") || quant.startsWith("TQ1") -> 0.45
            quant.startsWith("Q4") || quant.startsWith("IQ4") -> 0.58
            quant.startsWith("Q5") -> 0.70
            quant.startsWith("Q6") -> 0.82
            quant.startsWith("Q8") -> 1.05
            quant.startsWith("F16") || quant.startsWith("BF16") || quant.startsWith("FP16") -> 2.0
            quant.startsWith("F32") || quant.startsWith("FP32") -> 4.0
            else -> 0.6
        }

        fun estimateParams(totalBytes: Long, quant: String): Double {
            val params = totalBytes.toDouble() / (bytesPerParam(quant) * 1_000_000_000.0)
            return (params * 10.0).roundToInt() / 10.0
        }
    }
}
