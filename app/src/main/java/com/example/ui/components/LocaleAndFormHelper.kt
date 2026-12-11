package com.example.ui.components

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import com.example.R
import com.example.data.model.AppLanguage
import com.example.data.model.BufferSizePreset
import com.example.data.model.LayoutFormMode
import com.example.data.model.ScreenFormInfo
import com.example.data.model.SocPerformanceTelemetry
import com.example.data.model.SocTweakMode
import com.example.data.model.ThermalGuardMode
import com.example.data.model.ThermalSeverity
import com.example.data.model.TorrentSwarmStatus
import com.example.data.model.TvProfile
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Provides runtime-localized Android [Resources] so switching language updates all
 * translated strings immediately without restarting the Activity.
 */
val LocalAppResources = compositionLocalOf<Resources> {
    error("LocalAppResources must be provided at StreamBridge root")
}

@Composable
fun tr(@StringRes id: Int): String = LocalAppResources.current.getString(id)

@Composable
fun tr(@StringRes id: Int, vararg formatArgs: Any): String =
    LocalAppResources.current.getString(id, *formatArgs)

fun detectDeviceLanguage(): AppLanguage {
    val systemLocale = LocaleList.getDefault().takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
    return when (systemLocale.language.lowercase(Locale.US)) {
        "vi" -> AppLanguage.VI
        "zh" -> AppLanguage.ZH
        "th" -> AppLanguage.TH
        "ko" -> AppLanguage.KO
        "ja" -> AppLanguage.JA
        else -> AppLanguage.EN
    }
}

@Composable
fun rememberLocalizedContext(appLanguage: AppLanguage): Context {
    val baseContext = LocalContext.current
    val resolvedLanguage = remember(appLanguage) {
        if (appLanguage == AppLanguage.AUTO) detectDeviceLanguage() else appLanguage
    }
    return remember(baseContext, resolvedLanguage) {
        val targetLocale = when (resolvedLanguage) {
            AppLanguage.ZH -> Locale.SIMPLIFIED_CHINESE
            else -> Locale.forLanguageTag(resolvedLanguage.code)
        }
        val config = Configuration(baseContext.resources.configuration).apply {
            setLocale(targetLocale)
            setLayoutDirection(targetLocale)
        }
        baseContext.createConfigurationContext(config)
    }
}

@Composable
fun TvProfile.localizedTitle(): String = when (this) {
    TvProfile.TIZEN_2_4 -> tr(R.string.profile_tizen_title)
    TvProfile.UNIVERSAL_SAFE -> tr(R.string.profile_universal_title)
    TvProfile.MODERN_4K -> tr(R.string.profile_modern4k_title)
    TvProfile.NUVIO_APPLE_TV -> tr(R.string.profile_nuvio_title)
    TvProfile.AUDIO_BRIDGE_ONLY -> tr(R.string.profile_audio_title)
    TvProfile.DIRECT_CACHE_PROXY -> tr(R.string.profile_direct_title)
}

@Composable
fun TvProfile.localizedSubtitle(): String = when (this) {
    TvProfile.TIZEN_2_4 -> tr(R.string.profile_tizen_sub)
    TvProfile.UNIVERSAL_SAFE -> tr(R.string.profile_universal_sub)
    TvProfile.MODERN_4K -> tr(R.string.profile_modern4k_sub)
    TvProfile.NUVIO_APPLE_TV -> tr(R.string.profile_nuvio_sub)
    TvProfile.AUDIO_BRIDGE_ONLY -> tr(R.string.profile_audio_sub)
    TvProfile.DIRECT_CACHE_PROXY -> tr(R.string.profile_direct_sub)
}

@Composable
fun TvProfile.localizedBadge(): String = when (this) {
    TvProfile.TIZEN_2_4 -> tr(R.string.profile_tizen_badge)
    TvProfile.UNIVERSAL_SAFE -> tr(R.string.profile_universal_badge)
    TvProfile.MODERN_4K -> tr(R.string.profile_modern4k_badge)
    TvProfile.NUVIO_APPLE_TV -> tr(R.string.profile_nuvio_badge)
    TvProfile.AUDIO_BRIDGE_ONLY -> tr(R.string.profile_audio_badge)
    TvProfile.DIRECT_CACHE_PROXY -> tr(R.string.profile_direct_badge)
}

@Composable
fun SocTweakMode.localizedLabel(): String = when (this) {
    SocTweakMode.AUTO -> tr(R.string.soc_auto)
    SocTweakMode.SNAPDRAGON -> tr(R.string.soc_snapdragon)
    SocTweakMode.EXYNOS -> tr(R.string.soc_exynos)
}

@Composable
fun SocTweakMode.localizedDetail(): String = when (this) {
    SocTweakMode.AUTO -> tr(R.string.soc_detail_auto)
    SocTweakMode.SNAPDRAGON -> tr(R.string.soc_detail_snapdragon)
    SocTweakMode.EXYNOS -> tr(R.string.soc_detail_exynos)
}

@Composable
fun ThermalGuardMode.localizedLabel(): String = when (this) {
    ThermalGuardMode.SMART_GUARD -> tr(R.string.thermal_mode_smart)
    ThermalGuardMode.MAX_PERFORMANCE -> tr(R.string.thermal_mode_max)
    ThermalGuardMode.COOL_QUIET -> tr(R.string.thermal_mode_cool)
}

@Composable
fun ThermalGuardMode.localizedDetail(): String = when (this) {
    ThermalGuardMode.SMART_GUARD -> tr(R.string.thermal_detail_smart)
    ThermalGuardMode.MAX_PERFORMANCE -> tr(R.string.thermal_detail_max)
    ThermalGuardMode.COOL_QUIET -> tr(R.string.thermal_detail_cool)
}

@Composable
fun ThermalSeverity.localizedLabel(): String = when (this) {
    ThermalSeverity.COOL -> tr(R.string.thermal_sev_cool)
    ThermalSeverity.LIGHT -> tr(R.string.thermal_sev_light)
    ThermalSeverity.MODERATE -> tr(R.string.thermal_sev_moderate)
    ThermalSeverity.SEVERE -> tr(R.string.thermal_sev_severe)
    ThermalSeverity.CRITICAL -> tr(R.string.thermal_sev_critical)
}

@Composable
fun BufferSizePreset.localizedLabel(): String = when (this) {
    BufferSizePreset.AUTO -> tr(R.string.buffer_auto)
    else -> label
}

@Composable
fun TorrentSwarmStatus.localizedLabel(): String = when (this) {
    TorrentSwarmStatus.RESOLVING_METADATA -> tr(R.string.swarm_status_resolving)
    TorrentSwarmStatus.BUFFERING -> tr(R.string.swarm_status_buffering)
    TorrentSwarmStatus.STREAMING -> tr(R.string.swarm_status_streaming)
    TorrentSwarmStatus.SEEDING -> tr(R.string.swarm_status_seeding)
    TorrentSwarmStatus.ERROR -> tr(R.string.swarm_status_error)
}

@Composable
fun localizeClientActivity(rawActivity: String): String = when (rawActivity) {
    "Starting P2P" -> tr(R.string.activity_starting_p2p)
    "P2P Connected" -> tr(R.string.activity_p2p_connected)
    "Streaming P2P" -> tr(R.string.activity_streaming_p2p)
    "Streaming Video" -> tr(R.string.activity_streaming_video)
    "Stremio Connected" -> tr(R.string.activity_stremio_connected)
    "Browsing Addon" -> tr(R.string.activity_browsing_addon)
    else -> tr(R.string.activity_connected)
}

@Composable
fun localizeGuardSummary(
    telemetry: SocPerformanceTelemetry,
    mode: ThermalGuardMode
): String = when (mode) {
    ThermalGuardMode.MAX_PERFORMANCE -> tr(R.string.guard_summary_max)
    ThermalGuardMode.COOL_QUIET -> tr(R.string.guard_summary_quiet)
    ThermalGuardMode.SMART_GUARD -> when (telemetry.thermalSeverity) {
        ThermalSeverity.COOL -> tr(R.string.guard_summary_cool)
        ThermalSeverity.LIGHT -> tr(R.string.guard_summary_light)
        ThermalSeverity.MODERATE -> tr(R.string.guard_summary_moderate)
        ThermalSeverity.SEVERE, ThermalSeverity.CRITICAL -> tr(R.string.guard_summary_hot)
    }
}

@Composable
fun localizeBufferReason(
    telemetry: SocPerformanceTelemetry,
    preset: BufferSizePreset
): String {
    val tierLabel = telemetry.resolvedBufferTier.label
    return if (preset == BufferSizePreset.AUTO) {
        tr(R.string.buffer_auto_reason, tierLabel)
    } else {
        tr(R.string.buffer_manual_reason, preset.label)
    }
}

fun resolveScreenFormInfo(
    maxWidth: Dp,
    maxHeight: Dp,
    overrideMode: LayoutFormMode
): ScreenFormInfo {
    val widthDp = maxWidth.value.toInt().coerceAtLeast(1)
    val heightDp = maxHeight.value.toInt().coerceAtLeast(1)
    val longSide = max(widthDp, heightDp).toFloat()
    val shortSide = min(widthDp, heightDp).toFloat().coerceAtLeast(1f)
    val ratio = longSide / shortSide

    val ratioLabel = when {
        abs(ratio - (4f / 3f)) < 0.08f -> "4:3"
        abs(ratio - (3f / 2f)) < 0.08f -> "3:2"
        abs(ratio - (16f / 10f)) < 0.08f -> "16:10"
        abs(ratio - (16f / 9f)) < 0.09f -> "16:9"
        abs(ratio - (19.5f / 9f)) < 0.12f -> "19.5:9"
        abs(ratio - (20f / 9f)) < 0.12f -> "20:9"
        abs(ratio - (21f / 9f)) < 0.14f -> "21:9"
        else -> String.format(Locale.US, "%.2f:1", ratio)
    }

    val isLandscape = widthDp > heightDp
    val naturalTablet = shortSide >= 540f ||
        widthDp >= 720 ||
        (widthDp >= 600 && isLandscape && ratio >= 1.25f)

    val isTabletMode = when (overrideMode) {
        LayoutFormMode.TABLET -> true
        LayoutFormMode.PHONE -> false
        LayoutFormMode.AUTO -> naturalTablet
    }

    return ScreenFormInfo(
        isTabletMode = isTabletMode,
        widthDp = widthDp,
        heightDp = heightDp,
        aspectRatioLabel = ratioLabel,
        detectedFormLabel = if (naturalTablet) "Tablet" else "Phone"
    )
}
