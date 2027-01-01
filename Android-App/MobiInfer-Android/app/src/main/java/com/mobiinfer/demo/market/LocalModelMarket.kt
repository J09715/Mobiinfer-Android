package com.mobiinfer.demo.market

import com.mobiinfer.demo.ModelInfo

/**
 * Adapts locally imported/scanned models into [MarketEntry] values so they go
 * through the same [DeviceFitEvaluator] as market entries (P1 requirement:
 * local models get the same fit grading and reasons).
 */
object LocalModelMarket {
    fun toEntry(model: ModelInfo): MarketEntry {
        val type = when {
            model.isTts -> MarketModelType.TTS
            model.isH3Video -> MarketModelType.VIDEO
            model.isImage -> MarketModelType.IMAGE
            model.expertsDirectory != null -> MarketModelType.MOE
            model.projector != null -> MarketModelType.MULTIMODAL
            else -> MarketModelType.TEXT
        }
        val format = when (type) {
            MarketModelType.TTS -> MarketFormat.TTS
            MarketModelType.VIDEO -> MarketFormat.VIDEO
            MarketModelType.IMAGE -> MarketFormat.IMAGE
            else -> if (model.expertsDirectory != null) MarketFormat.TILED_MOE else MarketFormat.GGUF
        }
        val bytes = model.installedBytes.coerceAtLeast(0L)
        val quant = model.quant.ifBlank { "Q4_K_M" }
        val contextMax = model.contextLengthFromMetadata?.takeIf { it >= 512 } ?: model.maxContextSize
        val contextDefault = minOf(8192, contextMax)
        val mainPath = model.ggufFileName.ifBlank { "${model.id}.gguf" }
        val files = buildList {
            add(MarketFile(path = mainPath, bytes = bytes, role = MarketFileRole.MAIN))
            model.projectorFileName?.takeIf { it.isNotBlank() }?.let {
                add(MarketFile(path = it, bytes = 0L, role = MarketFileRole.PROJECTOR, optional = true))
            }
            model.draftFileName?.takeIf { it.isNotBlank() }?.let {
                add(MarketFile(path = it, bytes = 0L, role = MarketFileRole.DRAFT, optional = true))
            }
        }
        return MarketEntry(
            id = "local-${model.id}",
            title = model.displayName,
            family = model.family.id,
            architecture = model.architecture?.lowercase()?.takeIf { it.isNotBlank() } ?: model.family.id,
            type = type,
            format = format,
            paramsBillion = MarketProber.estimateParams(bytes, quant),
            quant = quant,
            backendHints = setOf(model.backend),
            files = files,
            source = MarketSource(),
            contextDefault = contextDefault,
            contextMax = contextMax,
            multimodal = model.projector != null,
            thinking = model.supportsThinkingFromMetadata,
            license = "local",
            verifiedBy = "local",
            localModelId = model.id,
        )
    }

    fun evaluate(
        profile: MarketDeviceProfile,
        models: List<ModelInfo>,
    ): List<MarketEvaluation> = models.map { model ->
        val entry = toEntry(model)
        MarketEvaluation(entry, DeviceFitEvaluator.evaluate(profile, entry))
    }.sortedWith(
        compareBy<MarketEvaluation> { it.fit.level.rank }
            .thenByDescending { it.fit.score }
            .thenBy { it.entry.title.lowercase() }
    )
}
