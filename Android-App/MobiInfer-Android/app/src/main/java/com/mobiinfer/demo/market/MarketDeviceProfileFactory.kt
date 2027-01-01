package com.mobiinfer.demo.market

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import com.mobiinfer.demo.CapabilityProbeCoordinator
import com.mobiinfer.demo.DeviceCapabilityProfile
import com.mobiinfer.demo.HexagonArch
import com.mobiinfer.demo.LlamaEngine
import com.mobiinfer.demo.RuntimeBackend

/** Builds the device profile the fit rules run against, using existing runtime probes. */
object MarketDeviceProfileFactory {
    fun fromContext(context: Context): MarketDeviceProfile {
        val appContext = context.applicationContext
        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo().also { activityManager?.getMemoryInfo(it) }
        val freeBytes = runCatching {
            StatFs(appContext.filesDir.absolutePath).availableBytes
        }.getOrDefault(0L)

        val staticProfile = DeviceCapabilityProfile.staticFor(appContext)
        val probed = LlamaEngine.isBackendProbed()
        val hexagonArch = HexagonArch.fromBackendDescription(LlamaEngine.getActiveBackendDescription())
            ?: CapabilityProbeCoordinator.cachedProfile()
                ?.backends?.get(com.mobiinfer.demo.ProbeBackend.HEXAGON)
                ?.rawArch?.takeIf { it > 0 }?.let { HexagonArch.fromArchVersion(it) }
            ?: HexagonArch.fromSocModel(staticProfile.socModel)
        val backends = buildSet {
            add(RuntimeBackend.CPU)
            if (probed) {
                add(LlamaEngine.getActiveBackend())
            } else if (hexagonArch != null) {
                // Native probe has not completed yet. The NPU build on a known
                // Hexagon SoC (v73+) can already offer NPU candidates; without
                // this the market's NPU filter would be empty on cold start.
                add(RuntimeBackend.NPU_HEXAGON)
            }
        }

        val lowVmem = if (probed) {
            LlamaEngine.isLowVmemDevice()
        } else {
            hexagonArch == HexagonArch.V73 || hexagonArch == HexagonArch.V75
        }

        return MarketDeviceProfile(
            ramBytes = memoryInfo.totalMem,
            freeStorageBytes = freeBytes,
            availableBackends = backends,
            hexagonArch = hexagonArch,
            lowVmem = lowVmem,
            socModel = staticProfile.socModel,
            sdkInt = Build.VERSION.SDK_INT,
            abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
        )
    }
}
