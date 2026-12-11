package com.example.data.model

enum class TvProfile(
    val id: String,
    val title: String,
    val subtitle: String,
    val badge: String,
    val transcodeHevc: Boolean,
    val transcodeAv1Vp9: Boolean,
    val transcodeAudio: Boolean,
    val remuxMkv: Boolean,
    val maxHeight: Int,
    val defaultBitrateMbps: Int,
    val autoTranscodeOnProbe: Boolean,
    val legacyHlsStrictMp4: Boolean
) {
    TIZEN_2_4(
        id = "tizen_2_4",
        title = "Samsung Tizen 2.4 (2016)",
        subtitle = "2016 K-Series safe cap: 1080p H.264 L4.1 + AAC MP4 at 6 Mbps, legacy HLS v3, strict MP4 headers & auto-transcode.",
        badge = "TIZEN 2.4 · 1080p · 6M",
        transcodeHevc = true,
        transcodeAv1Vp9 = true,
        transcodeAudio = true,
        remuxMkv = true,
        maxHeight = 1080,
        defaultBitrateMbps = 6,
        autoTranscodeOnProbe = true,
        legacyHlsStrictMp4 = true
    ),
    UNIVERSAL_SAFE(
        id = "universal_safe",
        title = "Universal TV Safe",
        subtitle = "Converts HEVC/AV1/VP9 + DTS/AC3/FLAC/MKV to H.264 + AAC MP4. Works on WebOS, Tizen, Roku & older TVs.",
        badge = "H.264 · AAC · MP4",
        transcodeHevc = true,
        transcodeAv1Vp9 = true,
        transcodeAudio = true,
        remuxMkv = true,
        maxHeight = 1080,
        defaultBitrateMbps = 8,
        autoTranscodeOnProbe = false,
        legacyHlsStrictMp4 = false
    ),
    MODERN_4K(
        id = "modern_4k",
        title = "Modern 4K Smart TV",
        subtitle = "Passes H.265/4K through, transcodes only AV1/VP9 video & unsupported audio (DTS/TrueHD/Opus/FLAC) to AAC.",
        badge = "HEVC OK · AAC",
        transcodeHevc = false,
        transcodeAv1Vp9 = true,
        transcodeAudio = true,
        remuxMkv = true,
        maxHeight = 0,
        defaultBitrateMbps = 14,
        autoTranscodeOnProbe = false,
        legacyHlsStrictMp4 = false
    ),
    NUVIO_APPLE_TV(
        id = "nuvio_apple_tv",
        title = "Nuvio / Apple TV HLS",
        subtitle = "Remuxes MKV/WebM into Apple-compatible MP4 & HLS playlists with AAC audio for Nuvio & tvOS.",
        badge = "HLS · MP4 · AAC",
        transcodeHevc = false,
        transcodeAv1Vp9 = true,
        transcodeAudio = true,
        remuxMkv = true,
        maxHeight = 0,
        defaultBitrateMbps = 12,
        autoTranscodeOnProbe = false,
        legacyHlsStrictMp4 = false
    ),
    AUDIO_BRIDGE_ONLY(
        id = "audio_bridge_only",
        title = "Audio-Only Bridge",
        subtitle = "Keeps original video untouched (zero video quality loss) and converts incompatible audio tracks to AAC.",
        badge = "Copy Video · AAC",
        transcodeHevc = false,
        transcodeAv1Vp9 = false,
        transcodeAudio = true,
        remuxMkv = true,
        maxHeight = 0,
        defaultBitrateMbps = 10,
        autoTranscodeOnProbe = false,
        legacyHlsStrictMp4 = false
    ),
    DIRECT_CACHE_PROXY(
        id = "direct_cache_proxy",
        title = "Direct Cache Proxy",
        subtitle = "Zero transcoding. Resolves redirects, caches byte ranges to disk, and serves clean 206 streams.",
        badge = "Direct · 206 Cache",
        transcodeHevc = false,
        transcodeAv1Vp9 = false,
        transcodeAudio = false,
        remuxMkv = false,
        maxHeight = 0,
        defaultBitrateMbps = 10,
        autoTranscodeOnProbe = false,
        legacyHlsStrictMp4 = false
    );

    companion object {
        fun fromId(id: String?): TvProfile = entries.firstOrNull { it.id == id } ?: TIZEN_2_4
    }
}

enum class SocTweakMode(
    val id: String,
    val label: String,
    val shortBadge: String,
    val detail: String
) {
    AUTO(
        id = "auto",
        label = "Auto-Detect",
        shortBadge = "AUTO SOC",
        detail = "Detects Snapdragon or Exynos silicon automatically and applies matching hardware encoder tweaks."
    ),
    SNAPDRAGON(
        id = "snapdragon",
        label = "Snapdragon",
        shortBadge = "SNAPDRAGON",
        detail = "Qualcomm Venus/Adreno: prioritizes c2.qti/OMX.qcom AVC, High Profile L4.1, VBR, 2s GOP."
    ),
    EXYNOS(
        id = "exynos",
        label = "Exynos",
        shortBadge = "EXYNOS",
        detail = "Samsung MFC safe mode: prioritizes c2.exynos/OMX.Exynos AVC, Main Profile L4.1, CBR, 1s GOP + stride fallback."
    );

    companion object {
        fun fromId(id: String?): SocTweakMode = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

data class DetectedSocInfo(
    val detectedVendor: SocTweakMode,
    val chipsetName: String,
    val manufacturer: String,
    val preferredHwEncoderName: String?
)

enum class AppLanguage(
    val code: String,
    val nativeLabel: String
) {
    AUTO("auto", "Auto"),
    EN("en", "English"),
    VI("vi", "Tiếng Việt"),
    ZH("zh", "中文"),
    TH("th", "ไทย"),
    KO("ko", "한국어"),
    JA("ja", "日本語");

    companion object {
        fun fromCode(code: String?): AppLanguage = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class AppThemeMode(val id: String) {
    SYSTEM("system"),
    SOFT_LIGHT("soft_light"),
    CALM_DARK("calm_dark");

    companion object {
        fun fromId(id: String?): AppThemeMode = entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

enum class ColorMixLevel(val id: String, val dynamicWeight: Float) {
    DREAM_CHASER("dream_chaser", 0.0f),
    BALANCED("balanced", 0.45f),
    WALLPAPER("wallpaper", 0.80f);

    companion object {
        fun fromId(id: String?): ColorMixLevel = entries.firstOrNull { it.id == id } ?: BALANCED
    }
}

enum class LayoutFormMode(val id: String) {
    AUTO("auto"),
    PHONE("phone"),
    TABLET("tablet");

    companion object {
        fun fromId(id: String?): LayoutFormMode = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

data class ScreenFormInfo(
    val isTabletMode: Boolean,
    val widthDp: Int,
    val heightDp: Int,
    val aspectRatioLabel: String,
    val detectedFormLabel: String
)

enum class BridgeMediaStatus {
    PROBED,
    DIRECT_READY,
    TRANSCODING,
    TRANSCODED_READY,
    ERROR
}

data class CodecFilterConfig(
    val serverPort: Int = 11470,
    val tvProfile: TvProfile = TvProfile.TIZEN_2_4,
    val transcodeHevcToH264: Boolean = true,
    val transcodeAv1Vp9ToH264: Boolean = true,
    val transcodeIncompatibleAudioToAac: Boolean = true,
    val remuxMkvToMp4: Boolean = true,
    val maxOutputHeight: Int = 1080,
    val targetVideoBitrateMbps: Int = 6,
    val autoTranscodeOnProbe: Boolean = true,
    val legacyHlsStrictMp4: Boolean = true,
    val socTweakMode: SocTweakMode = SocTweakMode.AUTO,
    val useSoftwareEncoder: Boolean = false,
    val enableDirtyFrag: Boolean = false,
    val appLanguage: AppLanguage = AppLanguage.AUTO,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val useMaterialYou: Boolean = true,
    val colorMixLevel: ColorMixLevel = ColorMixLevel.BALANCED,
    val layoutFormMode: LayoutFormMode = LayoutFormMode.AUTO,
    val maxCacheSizeMb: Int = 2048,
    val readAheadMb: Int = 16,
    val downstreamLimitMbps: Int = 0,
    val autoMemoryCleanup: Boolean = true,
    val p2pEnabled: Boolean = true,
    val p2pUploadLimitKbps: Int = 512,
    val p2pMaxConnections: Int = 60,
    val p2pIdlePurgeMinutes: Int = 5,
    val enableNsdDiscovery: Boolean = true,
    val keepWakeLock: Boolean = true,
    val autoResolveRedirects: Boolean = true,
    val customUserAgent: String = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) StreamBridge/1.0",
    val customReferer: String = ""
)

data class MediaProbeResult(
    val title: String,
    val sourceUri: String,
    val isLocalFile: Boolean,
    val containerFormat: String,
    val videoMime: String,
    val audioMime: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val bitrateBps: Long,
    val contentLengthBytes: Long,
    val needsVideoTranscode: Boolean,
    val needsAudioTranscode: Boolean,
    val needsContainerRemux: Boolean,
    val verdictTitle: String,
    val verdictDetail: String
) {
    val requiresBridgeProcessing: Boolean
        get() = needsVideoTranscode || needsAudioTranscode || needsContainerRemux
}

data class ConnectedTvClient(
    val ip: String,
    val deviceLabel: String,
    val lastActivity: String,
    val lastSeenMs: Long,
    val isStreamingNow: Boolean = false
)

data class ServerStats(
    val isRunning: Boolean = false,
    val lanIp: String = "127.0.0.1",
    val port: Int = 11470,
    val activeConnections: Int = 0,
    val connectedClients: List<ConnectedTvClient> = emptyList(),
    val totalRequestsServed: Long = 0,
    val totalBytesServed: Long = 0,
    val cacheHits: Long = 0,
    val cacheMisses: Long = 0,
    val currentThroughputBps: Long = 0,
    val diskCacheBytes: Long = 0,
    val transcodedBytes: Long = 0,
    val p2pCacheBytes: Long = 0,
    val activeP2pSwarms: Int = 0,
    val nsdRegistered: Boolean = false,
    val lastError: String? = null
) {
    val baseUrl: String get() = "http://$lanIp:$port"
    val stremioAddonUrl: String get() = "$baseUrl/manifest.json"
    val webPanelUrl: String get() = "$baseUrl/"
    val cacheHitRatioPercent: Int
        get() {
            val total = cacheHits + cacheMisses
            return if (total == 0L) 0 else ((cacheHits * 100) / total).toInt()
        }
}

data class SelfTestCheck(
    val id: String,
    val title: String,
    val passed: Boolean,
    val detail: String,
    val fixHint: String? = null
)

data class HardwareCodecInfo(
    val name: String,
    val mimeType: String,
    val label: String,
    val isEncoder: Boolean,
    val isHardwareAccelerated: Boolean
)

data class MemoryCleanupReport(
    val heapUsedMb: Int = 0,
    val heapMaxMb: Int = 0,
    val systemAvailMb: Int = 0,
    val systemTotalMb: Int = 0,
    val isLowMemory: Boolean = false,
    val lastCleanupTimestampMs: Long = 0L,
    val lastCleanupTrigger: String = "",
    val freedHeapMb: Int = 0,
    val clearedMetadataEntries: Int = 0,
    val removedTempFiles: Int = 0
)

enum class TorrentSwarmStatus {
    RESOLVING_METADATA,
    BUFFERING,
    STREAMING,
    SEEDING,
    ERROR
}

data class TorrentFileEntry(
    val index: Int,
    val name: String,
    val sizeBytes: Long,
    val isVideo: Boolean
)

data class TorrentSwarmUiState(
    val infoHash: String,
    val displayName: String,
    val status: TorrentSwarmStatus,
    val selectedFileIndex: Int = 0,
    val files: List<TorrentFileEntry> = emptyList(),
    val downloadRateBps: Long = 0L,
    val uploadRateBps: Long = 0L,
    val connectedPeers: Int = 0,
    val connectedSeeders: Int = 0,
    val progressPercent: Int = 0,
    val totalDownloadedBytes: Long = 0L,
    val totalUploadedBytes: Long = 0L,
    val activeStreamReaders: Int = 0,
    val lastAccessedMs: Long = 0L,
    val errorMessage: String? = null
)

data class TorrentEngineStatus(
    val isRunning: Boolean = false,
    val dhtNodes: Int = 0,
    val activeSwarmCount: Int = 0,
    val totalDownloadRateBps: Long = 0L,
    val totalUploadRateBps: Long = 0L,
    val cacheBytes: Long = 0L,
    val nativeLibraryAvailable: Boolean = true,
    val lastError: String? = null
)
