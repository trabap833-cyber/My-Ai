package com.example.ai.local

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import java.io.File

data class ModelCompatibilityResult(
    val isCompatible: Boolean,
    val blockingReason: String? = null,
    val ramWarning: String? = null
)

data class DeviceHardwareProfile(
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val isLowMemory: Boolean,
    val availableStorageBytes: Long,
    val cpuCores: Int,
    val supportedAbis: List<String>,
    val supportsArm64: Boolean,
    val supportsLiteRtNativeAbi: Boolean,
    val supportsOpenClGpuHint: Boolean,
    val recommendedLlmModelId: String,
    val compatibilitySummary: String
) {
    val totalRamGb: Double get() = totalRamBytes / (1024.0 * 1024.0 * 1024.0)
    val availableRamGb: Double get() = availableRamBytes / (1024.0 * 1024.0 * 1024.0)
    val availableStorageGb: Double get() = availableStorageBytes / (1024.0 * 1024.0 * 1024.0)
}

object DeviceHardwareEvaluator {

    fun availableStorageBytesForPath(directory: File): Long {
        val target = if (directory.exists()) directory else (directory.parentFile ?: File("."))
        return runCatching {
            val stat = StatFs(target.absolutePath)
            stat.availableBlocksLong * stat.blockSizeLong
        }.getOrDefault(0L)
    }

    fun checkFreeStorageForDownload(directory: File, bytesNeeded: Long): String? {
        if (bytesNeeded <= 0L) return null
        val avail = availableStorageBytesForPath(directory)
        if (avail <= 0L) return null // Unknown / Robolectric fallback without StatFs mount
        val safetyMargin = if (bytesNeeded >= 10L * 1024L * 1024L) {
            64L * 1024L * 1024L // 64 MiB headroom for multi-hundred MB models
        } else {
            4_096L
        }
        val required = bytesNeeded + safetyMargin
        return if (avail < required) {
            val needMb = "%.1f".format(required / (1024.0 * 1024.0))
            val availMb = "%.1f".format(avail / (1024.0 * 1024.0))
            "Insufficient storage space: needs $needMb MB free, but only $availMb MB is available."
        } else {
            null
        }
    }

    fun recommendedCpuThreads(cpuCores: Int): Int = when {
        cpuCores >= 6 -> 4
        cpuCores >= 3 -> 3
        cpuCores >= 2 -> 2
        else -> 1
    }

    fun estimatedRuntimeRamGb(
        spec: LocalLlmModelSpec,
        fileSizeBytes: Long = spec.expectedSizeBytes
    ): Double {
        val effectiveBytes = if (fileSizeBytes > 0L) fileSizeBytes else spec.expectedSizeBytes
        val modelGb = effectiveBytes / (1024.0 * 1024.0 * 1024.0)
        val runtimeOverheadGb = when {
            modelGb <= 0.5 -> 0.70
            modelGb <= 1.2 -> 0.90
            else -> 1.15
        }
        return modelGb + runtimeOverheadGb
    }

    fun recommendedMaxContextTokens(
        modelMaxContext: Int,
        profile: DeviceHardwareProfile?
    ): Int {
        val maxSupported = modelMaxContext.coerceAtLeast(512)
        val target = when {
            profile == null -> 2048
            profile.isLowMemory || profile.totalRamGb < 4.0 || profile.availableRamGb < 1.8 -> 1536
            profile.totalRamGb < 5.5 || profile.availableRamGb < 2.8 -> 2048
            else -> 3072
        }
        return target.coerceIn(512, maxSupported)
    }

    fun evaluateModelCompatibility(
        spec: LocalLlmModelSpec,
        profile: DeviceHardwareProfile?,
        fileSizeBytes: Long = spec.expectedSizeBytes
    ): ModelCompatibilityResult {
        if (profile == null) return ModelCompatibilityResult(isCompatible = true)
        if (!profile.supportsLiteRtNativeAbi && profile.supportedAbis.isNotEmpty()) {
            return ModelCompatibilityResult(
                isCompatible = false,
                blockingReason = "Unsupported CPU ABI (${profile.supportedAbis.joinToString()}). LiteRT-LM native inference library requires 64-bit arm64-v8a or x86_64."
            )
        }
        if (profile.totalRamGb + 0.30 < spec.minRamGb) {
            return ModelCompatibilityResult(
                isCompatible = false,
                blockingReason = "Insufficient device RAM (${"%.1f".format(profile.totalRamGb)} GB total vs ${spec.minRamGb} GB required by ${spec.name})."
            )
        }
        val estimatedNeededGb = estimatedRuntimeRamGb(spec, fileSizeBytes)
        val warning = when {
            profile.isLowMemory ->
                "Device is currently in Low Memory state (${"%.1f".format(profile.availableRamGb)} GB free). ${spec.name} (~${"%.1f".format(estimatedNeededGb)} GB RAM needed) may run slowly or swap; close background apps or use Qwen3 0.6B INT4."
            profile.availableRamGb > 0.0 && profile.availableRamGb + 0.15 < estimatedNeededGb ->
                "Tight free RAM: ${"%.1f".format(profile.availableRamGb)} GB free vs ~${"%.1f".format(estimatedNeededGb)} GB runtime estimate for ${spec.name}. Close background apps or switch to Qwen3 0.6B INT4 for best speed."
            else -> null
        }
        return ModelCompatibilityResult(
            isCompatible = true,
            ramWarning = warning
        )
    }

    /**
     * Conservative minimum *free* RAM floor before calling LiteRT-LM `Engine.initialize()`
     * to prevent native C++ OOM / SIGKILL crashes on memory-constrained Android devices.
     */
    fun minSafeFreeRamGbToLoad(
        spec: LocalLlmModelSpec,
        fileSizeBytes: Long = spec.expectedSizeBytes
    ): Double {
        val effectiveBytes = if (fileSizeBytes > 0L) fileSizeBytes else spec.expectedSizeBytes
        val modelGb = effectiveBytes / (1024.0 * 1024.0 * 1024.0)
        return when {
            modelGb <= 0.40 -> 0.85 // Qwen3 0.6B INT4 (~328 MB file)
            modelGb <= 0.80 -> 1.25 // Qwen3 0.6B INT8 (~585 MB file)
            else -> (modelGb + 0.90).coerceAtLeast(2.20) // Gemma 4 E2B (~2.4 GB file)
        }
    }

    fun evaluateLoadMemoryGuard(
        spec: LocalLlmModelSpec,
        profile: DeviceHardwareProfile?,
        fileSizeBytes: Long = spec.expectedSizeBytes
    ): ModelCompatibilityResult {
        val base = evaluateModelCompatibility(spec, profile, fileSizeBytes)
        if (!base.isCompatible || profile == null) return base

        val minFreeGb = minSafeFreeRamGbToLoad(spec, fileSizeBytes)
        val freeGb = profile.availableRamGb
        if (profile.isLowMemory && freeGb > 0.0 && freeGb < minFreeGb + 0.25) {
            return ModelCompatibilityResult(
                isCompatible = false,
                blockingReason = "Not enough free RAM right now (${"%.2f".format(freeGb)} GB free, Android Low Memory state). Close background apps before loading ${spec.name} (~${"%.2f".format(minFreeGb)} GB free needed)."
            )
        }
        if (freeGb > 0.0 && freeGb < minFreeGb) {
            return ModelCompatibilityResult(
                isCompatible = false,
                blockingReason = "Not enough free RAM to safely load ${spec.name}: ${"%.2f".format(freeGb)} GB free, need at least ~${"%.2f".format(minFreeGb)} GB free. Close background apps or use Qwen3 0.6B (Compact INT4)."
            )
        }
        return base
    }

    fun selectRecommendedModelId(
        totalRamGb: Double,
        availableRamGb: Double,
        isLowMemory: Boolean,
        availableStorageBytes: Long
    ): String {
        return when {
            !isLowMemory &&
                totalRamGb >= 6.0 &&
                availableRamGb >= 3.2 &&
                availableStorageBytes >= 3_500_000_000L -> "gemma-4-e2b-it"
            !isLowMemory &&
                totalRamGb >= 4.0 &&
                availableRamGb >= 1.9 &&
                availableStorageBytes >= 900_000_000L -> "qwen3-0.6b-int8"
            else -> "qwen3-0.6b-int4"
        }
    }

    fun evaluate(context: Context): DeviceHardwareProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(memInfo) }

        val totalRam = memInfo.totalMem.takeIf { it > 0L } ?: Runtime.getRuntime().maxMemory() * 8L
        val availRam = memInfo.availMem.takeIf { it > 0L } ?: (totalRam / 2L)
        val isLowMem = memInfo.lowMemory

        val targetDir: File = runCatching { context.filesDir }.getOrNull() ?: File(".")
        val availStorage = availableStorageBytesForPath(targetDir)

        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        val supportsArm64 = abis.any { it.equals("arm64-v8a", ignoreCase = true) }
        val supportsLiteRtNativeAbi = abis.isEmpty() || abis.any {
            it.equals("arm64-v8a", ignoreCase = true) || it.equals("x86_64", ignoreCase = true)
        }
        val totalRamGb = totalRam / (1024.0 * 1024.0 * 1024.0)
        val availableRamGb = availRam / (1024.0 * 1024.0 * 1024.0)

        val recommendedId = selectRecommendedModelId(
            totalRamGb = totalRamGb,
            availableRamGb = availableRamGb,
            isLowMemory = isLowMem,
            availableStorageBytes = availStorage
        )

        val summary = buildString {
            append("${"%.1f".format(totalRamGb)} GB RAM (${"%.1f".format(availableRamGb)} GB free)")
            append(" • $cores CPU cores")
            if (abis.isNotEmpty()) {
                append(" • ${abis.first()}")
            }
            if (!supportsLiteRtNativeAbi) {
                append(" • INCOMPATIBLE ABI: 64-bit arm64-v8a or x86_64 required for local LiteRT-LM.")
            } else if (!supportsArm64) {
                append(" • x86_64 emulator/CPU runtime detected.")
            } else if (totalRamGb < 3.0) {
                append(" • Low-RAM device (<3 GB): offline LLMs may be blocked to prevent OOM crashes.")
            } else if (recommendedId == "gemma-4-e2b-it") {
                append(" • Ready for Gemma 4 E2B or Qwen3 0.6B.")
            } else if (recommendedId == "qwen3-0.6b-int8") {
                append(" • Recommended: Qwen3 0.6B (INT8 or INT4).")
            } else {
                append(" • Recommended: Qwen3 0.6B INT4 (low free RAM safeguard).")
            }
        }

        return DeviceHardwareProfile(
            totalRamBytes = totalRam,
            availableRamBytes = availRam,
            isLowMemory = isLowMem,
            availableStorageBytes = availStorage,
            cpuCores = cores,
            supportedAbis = abis,
            supportsArm64 = supportsArm64,
            supportsLiteRtNativeAbi = supportsLiteRtNativeAbi,
            supportsOpenClGpuHint = supportsArm64 && totalRamGb >= 4.0 && !isLowMem && availableRamGb >= 2.0,
            recommendedLlmModelId = recommendedId,
            compatibilitySummary = summary
        )
    }
}

