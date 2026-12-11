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
import com.example.data.model.AppLanguage
import com.example.data.model.LayoutFormMode
import com.example.data.model.ScreenFormInfo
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
