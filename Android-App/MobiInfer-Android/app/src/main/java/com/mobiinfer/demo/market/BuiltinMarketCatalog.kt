package com.mobiinfer.demo.market

import com.mobiinfer.demo.RuntimeBackend
import com.mobiinfer.demo.model.ExternalMoEPackage
import com.mobiinfer.demo.model.ImagePackage
import com.mobiinfer.demo.model.ModelCatalog
import com.mobiinfer.demo.model.ModelPackage
import com.mobiinfer.demo.model.ModelVariant
import com.mobiinfer.demo.model.StandardGgufPackage
import kotlin.math.ceil

/**
 * Synthesizes market entries from the built-in model catalog so the market page
 * and the model manager can never drift apart: every non-retired variant that
 * ships an NPU-capable package is listed, with [MarketEntry.builtinModelId]
 * pointing back at the catalog id for download and install status.
 *
 * Previously these rows were hand-maintained in `assets/market/index.json`;
 * the JSON copies (bundled asset and remote `market/index.json`) now carry
 * only third-party entries, and [MarketCatalogMerger] drops any remote row
 * that claims a builtinModelId so stale cached indexes cannot resurrect the
 * broken hand-written ones (e.g. the old `krea2-turbo-q4` id).
 */
object BuiltinMarketCatalog {

    /** Display / evaluation metadata per built-in family id. */
    private data class FamilyMeta(
        val architecture: String,
        val paramsBillion: Double,
        val type: MarketModelType,
        val contextDefault: Int,
        val contextMax: Int,
        val multimodal: Boolean = false,
        val license: String = "apache-2.0",
        val notes: String? = null,
    )

    private val FAMILY_META: Map<String, FamilyMeta> = mapOf(
        "qwen4-35b-a3b" to FamilyMeta(
            architecture = "qwen4exp", paramsBillion = 35.0, type = MarketModelType.MOE,
            contextDefault = 32_768, contextMax = 131_072, multimodal = true,
        ),
        "qwen35-35b-a3b" to FamilyMeta(
            architecture = "qwen35moe", paramsBillion = 35.0, type = MarketModelType.MOE,
            contextDefault = 32_768, contextMax = 131_072, multimodal = true,
        ),
        "sage-a1.5" to FamilyMeta(
            architecture = "qwen3next", paramsBillion = 35.0, type = MarketModelType.MOE,
            contextDefault = 32_768, contextMax = 131_072, multimodal = true,
        ),
        "qwen3-30b-a3b" to FamilyMeta(
            architecture = "qwen3moe", paramsBillion = 30.0, type = MarketModelType.MOE,
            contextDefault = 16_384, contextMax = 32_768,
        ),
        "qwen3-vl-4b-instruct" to FamilyMeta(
            architecture = "qwen3vl", paramsBillion = 4.0, type = MarketModelType.MULTIMODAL,
            contextDefault = 8_192, contextMax = 32_768, multimodal = true,
        ),
        "minicpm5-15b-a2.5b" to FamilyMeta(
            architecture = "minicpm5", paramsBillion = 15.0, type = MarketModelType.MOE,
            contextDefault = 32_768, contextMax = 131_072,
        ),
        "minicpm-v-4.7" to FamilyMeta(
            architecture = "minicpm5_moe", paramsBillion = 35.0, type = MarketModelType.MULTIMODAL,
            contextDefault = 4_096, contextMax = 8_192, multimodal = true,
        ),
        "minicpm-o-5.5" to FamilyMeta(
            architecture = "minicpm5_moe", paramsBillion = 35.0, type = MarketModelType.MULTIMODAL,
            contextDefault = 32_768, contextMax = 32_768, multimodal = true,
        ),
    )

    private val IMAGE_FAMILY_META: Map<String, FamilyMeta> = mapOf(
        "sd-moss-image-fp16" to FamilyMeta(
            architecture = "moss-image", paramsBillion = 12.0, type = MarketModelType.IMAGE,
            contextDefault = 0, contextMax = 0,
        ),
        "sd-moss-image-q4" to FamilyMeta(
            architecture = "moss-image", paramsBillion = 12.0, type = MarketModelType.IMAGE,
            contextDefault = 0, contextMax = 0,
        ),
        "sd-krea2-turbo-q4" to FamilyMeta(
            architecture = "krea2", paramsBillion = 12.0, type = MarketModelType.IMAGE,
            contextDefault = 0, contextMax = 0,
        ),
        "sd-krea2-raw-q4" to FamilyMeta(
            architecture = "krea2", paramsBillion = 12.0, type = MarketModelType.IMAGE,
            contextDefault = 0, contextMax = 0,
        ),
        "sd-minimax-h3-pi15-q4" to FamilyMeta(
            architecture = "minimax-h3", paramsBillion = 12.0, type = MarketModelType.VIDEO,
            contextDefault = 0, contextMax = 0,
        ),
    )

    /** MoE tiled packages whose main GGUF bytes are unpinned: share of totalBytes that stays resident. */
    private const val MOE_RESIDENT_SHARE = 0.33

    fun entries(): List<MarketEntry> = ModelCatalog.variants
        .filter { !it.retired }
        .mapNotNull(::entryFor)

    private fun entryFor(variant: ModelVariant): MarketEntry? {
        val pkg = variant.packages.firstOrNull() ?: return null
        val meta = FAMILY_META[variant.family.id] ?: IMAGE_FAMILY_META[variant.family.id] ?: return null
        val backendHints = variant.packages.flatMapTo(LinkedHashSet()) { it.backends }
        val type = when (pkg) {
            is ImagePackage ->
                if (pkg.audioVaeFileName != null || variant.capabilities.video) {
                    MarketModelType.VIDEO
                } else {
                    MarketModelType.IMAGE
                }
            else -> meta.type
        }
        val format = when (pkg) {
            is ImagePackage ->
                if (type == MarketModelType.VIDEO) MarketFormat.VIDEO else MarketFormat.IMAGE
            is ExternalMoEPackage -> MarketFormat.TILED_MOE
            else -> MarketFormat.GGUF
        }
        val contextLimit = variant.capabilities.contextLimit
        val contextDefault = contextLimit?.coerceAtMost(meta.contextDefault) ?: meta.contextDefault
        val contextMax = contextLimit ?: meta.contextMax
        val files = filesFor(variant, pkg)
        val totalBytes = files.sumOf { it.bytes }.coerceAtLeast(0L)
        val resident = files.filter {
            it.role == MarketFileRole.MAIN || it.role == MarketFileRole.PROJECTOR || it.role == MarketFileRole.DRAFT
        }.sumOf { it.bytes }
        return MarketEntry(
            id = variant.id,
            title = variant.family.title,
            family = meta.architecture,
            architecture = meta.architecture,
            type = type,
            format = format,
            paramsBillion = meta.paramsBillion,
            quant = pkg.quant.ifBlank { pkg.label },
            backendHints = backendHints,
            files = files,
            source = MarketSource(hfRepo = pkg.source.hfRepo, msRepo = pkg.source.msRepo),
            contextDefault = contextDefault,
            contextMax = contextMax,
            multimodal = meta.multimodal || variant.capabilities.video,
            thinking = variant.capabilities.thinking,
            license = meta.license,
            verifiedBy = "builtin",
            notes = meta.notes,
            builtinModelId = variant.id,
            tags = listOf("builtin", variant.family.title),
            minRamGb = ceil(resident / 1e9 * 1.2).coerceAtLeast(4.0),
            minFreeStorageGb = ceil(totalBytes / 1e9 * 1.25).coerceAtLeast(4.0),
        )
    }

    private fun filesFor(variant: ModelVariant, pkg: ModelPackage): List<MarketFile> = when (pkg) {
        is ImagePackage -> buildList {
            add(MarketFile(pkg.gguf.path, pkg.gguf.bytes ?: 0L, role = MarketFileRole.MAIN))
            for ((path, bytes) in pkg.extraBytes) {
                add(MarketFile(path, bytes, role = MarketFileRole.EXTRA))
            }
        }
        is ExternalMoEPackage -> {
            val projectorBytes = pkg.projector?.bytes ?: 0L
            val draftBytes = pkg.draft?.bytes ?: 0L
            val mainBytes = pkg.gguf.bytes
                ?: ((pkg.totalBytes - projectorBytes - draftBytes).toDouble() * MOE_RESIDENT_SHARE).toLong()
            buildList {
                add(MarketFile(pkg.gguf.path, mainBytes.coerceAtLeast(0L), role = MarketFileRole.MAIN))
                pkg.projector?.let {
                    add(MarketFile(it.path, it.bytes ?: 0L, role = MarketFileRole.PROJECTOR, optional = true))
                }
                pkg.draft?.let {
                    add(MarketFile(it.path, it.bytes ?: 0L, role = MarketFileRole.DRAFT, optional = true))
                }
                val known = mainBytes + projectorBytes + draftBytes
                val expertsBytes = (pkg.totalBytes - known).coerceAtLeast(0L)
                if (expertsBytes > 0L) {
                    add(MarketFile("${pkg.expertsDir}/layer_00.bin", expertsBytes, role = MarketFileRole.EXPERT))
                }
            }
        }
        is StandardGgufPackage -> buildList {
            add(MarketFile(pkg.gguf.path, pkg.gguf.bytes ?: 0L, role = MarketFileRole.MAIN))
            pkg.projector?.let {
                add(MarketFile(it.path, it.bytes ?: 0L, role = MarketFileRole.PROJECTOR, optional = true))
            }
            pkg.acoustic?.let {
                add(MarketFile(it.path, it.bytes ?: 0L, role = MarketFileRole.EXTRA))
            }
        }
        else -> emptyList()
    }

    /** Every synthesized entry must keep the NPU hint of at least one package. */
    fun isNpuCapable(entry: MarketEntry): Boolean = RuntimeBackend.NPU_HEXAGON in entry.backendHints
}
