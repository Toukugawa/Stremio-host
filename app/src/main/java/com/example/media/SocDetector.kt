package com.example.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import com.example.data.model.DetectedSocInfo
import com.example.data.model.SocTweakMode
import java.util.Locale

object SocDetector {

    fun detectDeviceSoc(): DetectedSocInfo {
        val socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MANUFACTURER.orEmpty()
        } else {
            ""
        }
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty()
        } else {
            ""
        }
        val fingerprint = listOf(
            socManufacturer,
            socModel,
            Build.HARDWARE.orEmpty(),
            Build.BOARD.orEmpty(),
            Build.MANUFACTURER.orEmpty()
        ).joinToString(" ").lowercase(Locale.US)

        val allCodecs = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.toList()
        }.getOrDefault(emptyList())

        val avcEncoders = allCodecs.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals("video/avc", ignoreCase = true) }
        }
        val hevcDecoders = allCodecs.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals("video/hevc", ignoreCase = true) }
        }
        val av1Decoders = allCodecs.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals("video/av01", ignoreCase = true) }
        }
        val vp9Decoders = allCodecs.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals("video/x-vnd.on2.vp9", ignoreCase = true) }
        }

        val qcomEncoder = avcEncoders.firstOrNull { isSnapdragonCodec(it.name) }
        val exynosEncoder = avcEncoders.firstOrNull { isExynosCodec(it.name) }

        val detectedVendor = when {
            qcomEncoder != null ||
                fingerprint.contains("qcom") ||
                fingerprint.contains("qualcomm") ||
                fingerprint.contains("snapdragon") ||
                fingerprint.contains("sm8") ||
                fingerprint.contains("sm7") ||
                fingerprint.contains("sdm") ||
                fingerprint.contains("msm") -> SocTweakMode.SNAPDRAGON

            exynosEncoder != null ||
                fingerprint.contains("exynos") ||
                fingerprint.contains("samsungexynos") ||
                fingerprint.contains("universal") ||
                fingerprint.contains("s5e") -> SocTweakMode.EXYNOS

            else -> SocTweakMode.AUTO
        }

        val chipsetLabel = listOf(socManufacturer, socModel)
            .filter { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
            .joinToString(" ")
            .ifBlank {
                "${Build.HARDWARE.orEmpty()} (${Build.BOARD.orEmpty()})".trim()
            }

        val preferredHwEncoder = when (detectedVendor) {
            SocTweakMode.SNAPDRAGON -> qcomEncoder?.name
            SocTweakMode.EXYNOS -> exynosEncoder?.name
            SocTweakMode.AUTO -> avcEncoders.firstOrNull { isHardwareAccelerated(it) }?.name
        }

        val preferredHwHevcDecoder = when (detectedVendor) {
            SocTweakMode.SNAPDRAGON -> hevcDecoders.firstOrNull { isSnapdragonCodec(it.name) }?.name
            SocTweakMode.EXYNOS -> hevcDecoders.firstOrNull { isExynosCodec(it.name) }?.name
            SocTweakMode.AUTO -> null
        } ?: hevcDecoders.firstOrNull { isHardwareAccelerated(it) }?.name

        val hasHwHevc = hevcDecoders.any { isHardwareAccelerated(it) }
        val hasHwAv1 = av1Decoders.any { isHardwareAccelerated(it) }
        val hasHwVp9 = vp9Decoders.any { isHardwareAccelerated(it) }

        val architectureTag = when (detectedVendor) {
            SocTweakMode.SNAPDRAGON -> "Qualcomm Venus · Adreno"
            SocTweakMode.EXYNOS -> "Samsung MFC · Xclipse/Mali"
            SocTweakMode.AUTO -> "Android MediaCodec HW"
        }

        return DetectedSocInfo(
            detectedVendor = detectedVendor,
            chipsetName = chipsetLabel.ifBlank { Build.MODEL ?: "Android Device" },
            manufacturer = Build.MANUFACTURER ?: "Android",
            preferredHwEncoderName = preferredHwEncoder,
            architectureTag = architectureTag,
            cpuCoreCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(2),
            hasHwAvcEncoder = preferredHwEncoder != null,
            hasHwHevcDecoder = hasHwHevc,
            hasHwAv1Decoder = hasHwAv1,
            hasHwVp9Decoder = hasHwVp9,
            supportsHdrToneMap = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            preferredHwHevcDecoderName = preferredHwHevcDecoder
        )
    }

    fun resolveEffectiveSoc(requested: SocTweakMode, detected: DetectedSocInfo): SocTweakMode {
        return if (requested == SocTweakMode.AUTO) detected.detectedVendor else requested
    }

    fun isHardwareAccelerated(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated
        }
        return !isSoftwareCodec(info.name)
    }

    fun isSnapdragonCodec(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower.startsWith("c2.qti.") || lower.startsWith("omx.qcom.")
    }

    fun isExynosCodec(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower.startsWith("c2.exynos.") ||
            lower.startsWith("omx.exynos.") ||
            lower.startsWith("c2.sec.") ||
            lower.startsWith("omx.sec.")
    }

    fun isSoftwareCodec(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower.startsWith("c2.android.") ||
            lower.startsWith("omx.google.") ||
            lower.contains(".sw.")
    }
}
