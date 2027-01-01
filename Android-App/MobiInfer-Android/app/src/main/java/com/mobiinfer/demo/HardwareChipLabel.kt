package com.mobiinfer.demo

/**
 * Pure label model for the toolbar hardware badge (`tv_hw_chip`).
 *
 * Kept free of Android resources so the mapping from runtime capability state
 * to a badge can be unit tested on the JVM.
 */
object HardwareChipLabel {

    sealed interface Content {
        /** Backend probe has not published a result yet. */
        data object Probing : Content

        /** Hexagon NPU is active; [archVersion] is the selected HTP arch (e.g. 75) when known. */
        data class Npu(val archVersion: Int?) : Content

        /** Vulkan GPU fallback. */
        data object Vulkan : Content

        /** CPU fallback. */
        data object Cpu : Content
    }

    @JvmOverloads
    fun of(backend: RuntimeBackend?, hexagonArchVersion: Int? = null): Content = when (backend) {
        null -> Content.Probing
        RuntimeBackend.NPU_HEXAGON -> Content.Npu(hexagonArchVersion)
        RuntimeBackend.GPU_VULKAN -> Content.Vulkan
        else -> Content.Cpu
    }
}
