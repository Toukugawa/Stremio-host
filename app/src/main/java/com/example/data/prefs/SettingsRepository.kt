package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.BufferSizePreset
import com.example.data.model.CodecFilterConfig
import com.example.data.model.ThermalGuardMode
import com.example.data.model.TvProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "streambridge_settings"
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SERVER_PORT = intPreferencesKey("server_port")
        val TV_PROFILE = stringPreferencesKey("tv_profile")
        val TRANSCODE_HEVC = booleanPreferencesKey("transcode_hevc")
        val TRANSCODE_AV1_VP9 = booleanPreferencesKey("transcode_av1_vp9")
        val TRANSCODE_AUDIO = booleanPreferencesKey("transcode_audio")
        val REMUX_MKV = booleanPreferencesKey("remux_mkv")
        val MAX_OUTPUT_HEIGHT = intPreferencesKey("max_output_height")
        val TARGET_BITRATE_MBPS = intPreferencesKey("target_bitrate_mbps")
        val AUTO_TRANSCODE_ON_PROBE = booleanPreferencesKey("auto_transcode_on_probe")
        val LEGACY_HLS_STRICT_MP4 = booleanPreferencesKey("legacy_hls_strict_mp4")
        val SOC_TWEAK_MODE = stringPreferencesKey("soc_tweak_mode")
        val THERMAL_GUARD_MODE = stringPreferencesKey("thermal_guard_mode")
        val BUFFER_SIZE_PRESET = stringPreferencesKey("buffer_size_preset")
        val HDR_TO_SDR_TONE_MAP = booleanPreferencesKey("hdr_to_sdr_tone_map")
        val TURBO_CODEC_RATE = booleanPreferencesKey("turbo_codec_rate")
        val ADAPTIVE_WORKLOAD = booleanPreferencesKey("adaptive_workload")
        val HIGH_THROUGHPUT_TCP = booleanPreferencesKey("high_throughput_tcp")
        val USE_SOFTWARE_ENCODER = booleanPreferencesKey("use_software_encoder")
        val ENABLE_DIRTY_FRAG = booleanPreferencesKey("enable_dirty_frag")
        val APP_LANGUAGE = stringPreferencesKey("app_language")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val USE_MATERIAL_YOU = booleanPreferencesKey("use_material_you")
        val COLOR_MIX_LEVEL = stringPreferencesKey("color_mix_level")
        val LAYOUT_FORM_MODE = stringPreferencesKey("layout_form_mode")
        val MAX_CACHE_MB = intPreferencesKey("max_cache_mb")
        val READ_AHEAD_MB = intPreferencesKey("read_ahead_mb")
        val DOWNSTREAM_LIMIT_MBPS = intPreferencesKey("downstream_limit_mbps")
        val AUTO_MEMORY_CLEANUP = booleanPreferencesKey("auto_memory_cleanup")
        val P2P_ENABLED = booleanPreferencesKey("p2p_enabled")
        val P2P_UPLOAD_LIMIT_KBPS = intPreferencesKey("p2p_upload_limit_kbps")
        val P2P_MAX_CONNECTIONS = intPreferencesKey("p2p_max_connections")
        val P2P_IDLE_PURGE_MINUTES = intPreferencesKey("p2p_idle_purge_minutes")
        val ENABLE_NSD = booleanPreferencesKey("enable_nsd")
        val KEEP_WAKE_LOCK = booleanPreferencesKey("keep_wake_lock")
        val AUTO_RESOLVE_REDIRECTS = booleanPreferencesKey("auto_resolve_redirects")
        val CUSTOM_USER_AGENT = stringPreferencesKey("custom_user_agent")
        val CUSTOM_REFERER = stringPreferencesKey("custom_referer")
    }

    val configFlow: Flow<CodecFilterConfig> = context.settingsDataStore.data.map { prefs ->
        val default = CodecFilterConfig()
        CodecFilterConfig(
            serverPort = prefs[Keys.SERVER_PORT] ?: default.serverPort,
            tvProfile = TvProfile.fromId(prefs[Keys.TV_PROFILE]),
            transcodeHevcToH264 = prefs[Keys.TRANSCODE_HEVC] ?: default.transcodeHevcToH264,
            transcodeAv1Vp9ToH264 = prefs[Keys.TRANSCODE_AV1_VP9] ?: default.transcodeAv1Vp9ToH264,
            transcodeIncompatibleAudioToAac = prefs[Keys.TRANSCODE_AUDIO] ?: default.transcodeIncompatibleAudioToAac,
            remuxMkvToMp4 = prefs[Keys.REMUX_MKV] ?: default.remuxMkvToMp4,
            maxOutputHeight = prefs[Keys.MAX_OUTPUT_HEIGHT] ?: default.maxOutputHeight,
            targetVideoBitrateMbps = prefs[Keys.TARGET_BITRATE_MBPS] ?: default.targetVideoBitrateMbps,
            autoTranscodeOnProbe = prefs[Keys.AUTO_TRANSCODE_ON_PROBE] ?: default.autoTranscodeOnProbe,
            legacyHlsStrictMp4 = prefs[Keys.LEGACY_HLS_STRICT_MP4] ?: default.legacyHlsStrictMp4,
            socTweakMode = com.example.data.model.SocTweakMode.fromId(prefs[Keys.SOC_TWEAK_MODE]),
            thermalGuardMode = ThermalGuardMode.fromId(prefs[Keys.THERMAL_GUARD_MODE]),
            bufferSizePreset = BufferSizePreset.fromId(prefs[Keys.BUFFER_SIZE_PRESET]),
            hdrToSdrToneMapEnabled = prefs[Keys.HDR_TO_SDR_TONE_MAP] ?: default.hdrToSdrToneMapEnabled,
            turboCodecOperatingRate = prefs[Keys.TURBO_CODEC_RATE] ?: default.turboCodecOperatingRate,
            adaptiveWorkloadScheduler = prefs[Keys.ADAPTIVE_WORKLOAD] ?: default.adaptiveWorkloadScheduler,
            highThroughputTcpEnabled = prefs[Keys.HIGH_THROUGHPUT_TCP] ?: default.highThroughputTcpEnabled,
            useSoftwareEncoder = prefs[Keys.USE_SOFTWARE_ENCODER] ?: default.useSoftwareEncoder,
            enableDirtyFrag = prefs[Keys.ENABLE_DIRTY_FRAG] ?: default.enableDirtyFrag,
            appLanguage = com.example.data.model.AppLanguage.fromCode(prefs[Keys.APP_LANGUAGE]),
            themeMode = com.example.data.model.AppThemeMode.fromId(prefs[Keys.THEME_MODE]),
            useMaterialYou = prefs[Keys.USE_MATERIAL_YOU] ?: default.useMaterialYou,
            colorMixLevel = com.example.data.model.ColorMixLevel.fromId(prefs[Keys.COLOR_MIX_LEVEL]),
            layoutFormMode = com.example.data.model.LayoutFormMode.fromId(prefs[Keys.LAYOUT_FORM_MODE]),
            maxCacheSizeMb = prefs[Keys.MAX_CACHE_MB] ?: default.maxCacheSizeMb,
            readAheadMb = prefs[Keys.READ_AHEAD_MB] ?: default.readAheadMb,
            downstreamLimitMbps = prefs[Keys.DOWNSTREAM_LIMIT_MBPS] ?: default.downstreamLimitMbps,
            autoMemoryCleanup = prefs[Keys.AUTO_MEMORY_CLEANUP] ?: default.autoMemoryCleanup,
            p2pEnabled = prefs[Keys.P2P_ENABLED] ?: default.p2pEnabled,
            p2pUploadLimitKbps = prefs[Keys.P2P_UPLOAD_LIMIT_KBPS] ?: default.p2pUploadLimitKbps,
            p2pMaxConnections = prefs[Keys.P2P_MAX_CONNECTIONS] ?: default.p2pMaxConnections,
            p2pIdlePurgeMinutes = prefs[Keys.P2P_IDLE_PURGE_MINUTES] ?: default.p2pIdlePurgeMinutes,
            enableNsdDiscovery = prefs[Keys.ENABLE_NSD] ?: default.enableNsdDiscovery,
            keepWakeLock = prefs[Keys.KEEP_WAKE_LOCK] ?: default.keepWakeLock,
            autoResolveRedirects = prefs[Keys.AUTO_RESOLVE_REDIRECTS] ?: default.autoResolveRedirects,
            customUserAgent = prefs[Keys.CUSTOM_USER_AGENT] ?: default.customUserAgent,
            customReferer = prefs[Keys.CUSTOM_REFERER] ?: default.customReferer
        )
    }

    suspend fun getCurrentConfig(): CodecFilterConfig = configFlow.first()

    suspend fun applyTvProfile(profile: TvProfile) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.TV_PROFILE] = profile.id
            prefs[Keys.TRANSCODE_HEVC] = profile.transcodeHevc
            prefs[Keys.TRANSCODE_AV1_VP9] = profile.transcodeAv1Vp9
            prefs[Keys.TRANSCODE_AUDIO] = profile.transcodeAudio
            prefs[Keys.REMUX_MKV] = profile.remuxMkv
            prefs[Keys.MAX_OUTPUT_HEIGHT] = profile.maxHeight
            prefs[Keys.TARGET_BITRATE_MBPS] = profile.defaultBitrateMbps
            prefs[Keys.AUTO_TRANSCODE_ON_PROBE] = profile.autoTranscodeOnProbe
            prefs[Keys.LEGACY_HLS_STRICT_MP4] = profile.legacyHlsStrictMp4
            if (profile == TvProfile.TIZEN_2_4) {
                prefs[Keys.ENABLE_DIRTY_FRAG] = false
            }
        }
    }

    suspend fun updateConfig(transform: (CodecFilterConfig) -> CodecFilterConfig) {
        val updated = transform(getCurrentConfig())
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.SERVER_PORT] = updated.serverPort.coerceIn(1024, 65535)
            prefs[Keys.TV_PROFILE] = updated.tvProfile.id
            prefs[Keys.TRANSCODE_HEVC] = updated.transcodeHevcToH264
            prefs[Keys.TRANSCODE_AV1_VP9] = updated.transcodeAv1Vp9ToH264
            prefs[Keys.TRANSCODE_AUDIO] = updated.transcodeIncompatibleAudioToAac
            prefs[Keys.REMUX_MKV] = updated.remuxMkvToMp4
            prefs[Keys.MAX_OUTPUT_HEIGHT] = updated.maxOutputHeight
            prefs[Keys.TARGET_BITRATE_MBPS] = updated.targetVideoBitrateMbps.coerceIn(2, 30)
            prefs[Keys.AUTO_TRANSCODE_ON_PROBE] = updated.autoTranscodeOnProbe
            prefs[Keys.LEGACY_HLS_STRICT_MP4] = updated.legacyHlsStrictMp4
            prefs[Keys.SOC_TWEAK_MODE] = updated.socTweakMode.id
            prefs[Keys.THERMAL_GUARD_MODE] = updated.thermalGuardMode.id
            prefs[Keys.BUFFER_SIZE_PRESET] = updated.bufferSizePreset.id
            prefs[Keys.HDR_TO_SDR_TONE_MAP] = updated.hdrToSdrToneMapEnabled
            prefs[Keys.TURBO_CODEC_RATE] = updated.turboCodecOperatingRate
            prefs[Keys.ADAPTIVE_WORKLOAD] = updated.adaptiveWorkloadScheduler
            prefs[Keys.HIGH_THROUGHPUT_TCP] = updated.highThroughputTcpEnabled
            prefs[Keys.USE_SOFTWARE_ENCODER] = updated.useSoftwareEncoder
            prefs[Keys.ENABLE_DIRTY_FRAG] = updated.enableDirtyFrag
            prefs[Keys.APP_LANGUAGE] = updated.appLanguage.code
            prefs[Keys.THEME_MODE] = updated.themeMode.id
            prefs[Keys.USE_MATERIAL_YOU] = updated.useMaterialYou
            prefs[Keys.COLOR_MIX_LEVEL] = updated.colorMixLevel.id
            prefs[Keys.LAYOUT_FORM_MODE] = updated.layoutFormMode.id
            prefs[Keys.MAX_CACHE_MB] = updated.maxCacheSizeMb.coerceIn(256, 8192)
            prefs[Keys.READ_AHEAD_MB] = updated.readAheadMb.coerceIn(2, 64)
            prefs[Keys.DOWNSTREAM_LIMIT_MBPS] = updated.downstreamLimitMbps.coerceIn(0, 100)
            prefs[Keys.AUTO_MEMORY_CLEANUP] = updated.autoMemoryCleanup
            prefs[Keys.P2P_ENABLED] = updated.p2pEnabled
            prefs[Keys.P2P_UPLOAD_LIMIT_KBPS] = updated.p2pUploadLimitKbps.coerceIn(0, 10240)
            prefs[Keys.P2P_MAX_CONNECTIONS] = updated.p2pMaxConnections.coerceIn(15, 200)
            prefs[Keys.P2P_IDLE_PURGE_MINUTES] = updated.p2pIdlePurgeMinutes.coerceIn(1, 60)
            prefs[Keys.ENABLE_NSD] = updated.enableNsdDiscovery
            prefs[Keys.KEEP_WAKE_LOCK] = updated.keepWakeLock
            prefs[Keys.AUTO_RESOLVE_REDIRECTS] = updated.autoResolveRedirects
            prefs[Keys.CUSTOM_USER_AGENT] = updated.customUserAgent
            prefs[Keys.CUSTOM_REFERER] = updated.customReferer
        }
    }
}
