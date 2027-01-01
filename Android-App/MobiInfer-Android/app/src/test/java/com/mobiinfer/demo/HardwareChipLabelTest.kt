package com.mobiinfer.demo

import org.junit.Assert.assertEquals
import org.junit.Test

class HardwareChipLabelTest {

    @Test
    fun probingBeforeAnyBackendIsPublished() {
        assertEquals(HardwareChipLabel.Content.Probing, HardwareChipLabel.of(null))
        assertEquals(HardwareChipLabel.Content.Probing, HardwareChipLabel.of(null, 75))
    }

    @Test
    fun hexagonNpuCarriesArchVersionWhenKnown() {
        assertEquals(HardwareChipLabel.Content.Npu(75), HardwareChipLabel.of(RuntimeBackend.NPU_HEXAGON, 75))
        assertEquals(HardwareChipLabel.Content.Npu(79), HardwareChipLabel.of(RuntimeBackend.NPU_HEXAGON, 79))
        assertEquals(HardwareChipLabel.Content.Npu(null), HardwareChipLabel.of(RuntimeBackend.NPU_HEXAGON, null))
        // A stale arch value must not leak into non-NPU backends.
        assertEquals(HardwareChipLabel.Content.Vulkan, HardwareChipLabel.of(RuntimeBackend.GPU_VULKAN, 75))
    }

    @Test
    fun fallbackBackendsAreLabelledSeparately() {
        assertEquals(HardwareChipLabel.Content.Vulkan, HardwareChipLabel.of(RuntimeBackend.GPU_VULKAN))
        assertEquals(HardwareChipLabel.Content.Cpu, HardwareChipLabel.of(RuntimeBackend.CPU))
    }

    @Test
    fun snapdragon8Gen3MapsToNpuV75() {
        val arch = HexagonArch.fromSocModel("SM8650-AC")
        assertEquals(HexagonArch.V75, arch)
        assertEquals(
            HardwareChipLabel.Content.Npu(75),
            HardwareChipLabel.of(RuntimeBackend.NPU_HEXAGON, arch?.version)
        )
    }
}
