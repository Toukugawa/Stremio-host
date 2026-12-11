package com.example.media

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.example.data.model.CodecFilterConfig
import com.example.data.model.HardwareCodecInfo
import com.example.data.model.MediaProbeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

class CodecInspector(private val context: Context) {

    private val probeClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun probeMedia(
        sourceUri: String,
        isLocalFile: Boolean,
        config: CodecFilterConfig,
        customTitle: String? = null
    ): MediaProbeResult = withContext(Dispatchers.IO) {
        var contentLength = -1L
        var detectedMimeHeader = ""
        var resolvedUrl = sourceUri.trim()

        if (!isLocalFile) {
            runCatching {
                val reqBuilder = Request.Builder()
                    .url(resolvedUrl)
                    .head()
                    .header("User-Agent", config.customUserAgent)
                if (config.customReferer.isNotBlank()) {
                    reqBuilder.header("Referer", config.customReferer.trim())
                }
                probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        resolvedUrl = resp.request.url.toString()
                        contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        detectedMimeHeader = resp.header("Content-Type").orEmpty()
                    }
                }
            }
        } else {
            runCatching {
                val uri = sourceUri.toUri()
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0) contentLength = cursor.getLong(sizeIdx)
                    }
                }
                detectedMimeHeader = context.contentResolver.getType(uri).orEmpty()
            }
        }

        val resolvedTitle = customTitle?.takeIf { it.isNotBlank() }
            ?: extractDisplayName(sourceUri, isLocalFile)

        var videoMime = "unknown"
        var audioMime = "unknown"
        var width = 0
        var height = 0
        var durationMs = 0L
        var bitrateBps = 0L

        val container = detectContainer(resolvedUrl, detectedMimeHeader)

        if (container != "HLS") {
            val extractor = MediaExtractor()
            try {
                if (isLocalFile) {
                    extractor.setDataSource(context, sourceUri.toUri(), null)
                } else {
                    val headers = mutableMapOf("User-Agent" to config.customUserAgent)
                    if (config.customReferer.isNotBlank()) {
                        headers["Referer"] = config.customReferer.trim()
                    }
                    extractor.setDataSource(resolvedUrl, headers)
                }

                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/") && videoMime == "unknown") {
                        videoMime = mime
                        width = format.getIntOrZero(MediaFormat.KEY_WIDTH)
                        height = format.getIntOrZero(MediaFormat.KEY_HEIGHT)
                        durationMs = maxOf(durationMs, format.getLongOrZero(MediaFormat.KEY_DURATION) / 1000L)
                        bitrateBps = format.getIntOrZero(MediaFormat.KEY_BIT_RATE).toLong()
                    } else if (mime.startsWith("audio/") && audioMime == "unknown") {
                        audioMime = mime
                        durationMs = maxOf(durationMs, format.getLongOrZero(MediaFormat.KEY_DURATION) / 1000L)
                    }
                }
            } catch (_: Exception) {
                // Fallback to URL/extension heuristics when remote servers block MediaExtractor range probe
                if (videoMime == "unknown") {
                    videoMime = inferVideoMimeFromName(resolvedUrl, resolvedTitle)
                }
                if (audioMime == "unknown") {
                    audioMime = inferAudioMimeFromName(resolvedUrl, resolvedTitle)
                }
            } finally {
                runCatching { extractor.release() }
            }
        } else {
            videoMime = "application/vnd.apple.mpegurl"
            audioMime = "audio/mp4a-latm"
        }

        evaluateCompatibility(
            title = resolvedTitle,
            sourceUri = if (isLocalFile) sourceUri else resolvedUrl,
            isLocalFile = isLocalFile,
            container = container,
            videoMime = videoMime,
            audioMime = audioMime,
            width = width,
            height = height,
            durationMs = durationMs,
            bitrateBps = bitrateBps,
            contentLength = contentLength,
            config = config
        )
    }

    fun evaluateCompatibility(
        title: String,
        sourceUri: String,
        isLocalFile: Boolean,
        container: String,
        videoMime: String,
        audioMime: String,
        width: Int,
        height: Int,
        durationMs: Long,
        bitrateBps: Long,
        contentLength: Long,
        config: CodecFilterConfig
    ): MediaProbeResult {
        val vLower = videoMime.lowercase(Locale.US)
        val aLower = audioMime.lowercase(Locale.US)
        val cUpper = container.uppercase(Locale.US)

        val isHevc = vLower.contains("hevc") || vLower.contains("h265") || vLower.contains("hvc1")
        val isAv1OrVp9 = vLower.contains("av01") || vLower.contains("vp9") || vLower.contains("vp8")
        val exceedsHeight = config.maxOutputHeight > 0 && height > config.maxOutputHeight
        val isTizen24 = config.tvProfile == com.example.data.model.TvProfile.TIZEN_2_4
        val exceedsTizenBitrate = isTizen24 && bitrateBps > (config.targetVideoBitrateMbps * 1_350_000L)

        val needsVideoTranscode =
            (isHevc && config.transcodeHevcToH264) ||
                (isAv1OrVp9 && config.transcodeAv1Vp9ToH264) ||
                exceedsHeight ||
                exceedsTizenBitrate

        val isIncompatibleAudio = aLower != "unknown" &&
            !aLower.contains("mp4a") &&
            !aLower.contains("aac") &&
            !aLower.contains("mpeg")

        val needsAudioTranscode = isIncompatibleAudio && config.transcodeIncompatibleAudioToAac

        val isNonMp4Container = cUpper in setOf("MKV", "WEBM", "AVI", "MOV", "FLV", "TS")
        val needsContainerRemux = isNonMp4Container && config.remuxMkvToMp4

        val issues = mutableListOf<String>()
        if (needsVideoTranscode) {
            val reason = when {
                isHevc -> "HEVC/H.265 -> H.264"
                isAv1OrVp9 -> "${friendlyCodecName(videoMime)} -> H.264"
                exceedsHeight -> "${height}p -> ${config.maxOutputHeight}p H.264"
                else -> "Bitrate cap -> ${config.targetVideoBitrateMbps} Mbps H.264"
            }
            issues.add(reason)
        }
        if (needsAudioTranscode) {
            issues.add("${friendlyCodecName(audioMime)} -> AAC")
        }
        if (needsContainerRemux) {
            issues.add("$cUpper -> MP4")
        }

        val (verdictTitle, verdictDetail) = if (issues.isEmpty()) {
            val titleText = if (isTizen24) "Tizen 2.4 Direct Play Ready" else "TV Direct Play Ready"
            titleText to
                "Compatible with ${config.tvProfile.title}. StreamBridge will serve via local byte-range cache with strict MP4 headers."
        } else {
            val titleText = if (isTizen24) "Tizen 2.4 Bridge Needed" else "Bridge Filter Needed"
            titleText to
                "TV playback fix: ${issues.joinToString(" · ")}. Hardware transcode/remux prevents 2016 AVPlay black-screen and silent-audio errors."
        }

        return MediaProbeResult(
            title = title,
            sourceUri = sourceUri,
            isLocalFile = isLocalFile,
            containerFormat = cUpper,
            videoMime = videoMime,
            audioMime = audioMime,
            width = width,
            height = height,
            durationMs = durationMs,
            bitrateBps = bitrateBps,
            contentLengthBytes = contentLength,
            needsVideoTranscode = needsVideoTranscode,
            needsAudioTranscode = needsAudioTranscode,
            needsContainerRemux = needsContainerRemux,
            verdictTitle = verdictTitle,
            verdictDetail = verdictDetail
        )
    }

    fun inspectDeviceHardwareCodecs(): List<HardwareCodecInfo> {
        val targetMimes = listOf(
            "video/avc" to "H.264 (AVC)",
            "video/hevc" to "H.265 (HEVC)",
            "video/x-vnd.on2.vp9" to "VP9",
            "video/av01" to "AV1",
            "audio/mp4a-latm" to "AAC-LC",
            "audio/ac3" to "Dolby AC-3",
            "audio/eac3" to "Dolby E-AC-3",
            "audio/opus" to "Opus"
        )
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val results = mutableListOf<HardwareCodecInfo>()

        for ((mime, label) in targetMimes) {
            val encoder = codecs.firstOrNull { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            if (encoder != null) {
                results.add(
                    HardwareCodecInfo(
                        name = encoder.name,
                        mimeType = mime,
                        label = "$label Encoder",
                        isEncoder = true,
                        isHardwareAccelerated = isHardwareCodec(encoder)
                    )
                )
            }
            val decoder = codecs.firstOrNull { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            if (decoder != null) {
                results.add(
                    HardwareCodecInfo(
                        name = decoder.name,
                        mimeType = mime,
                        label = "$label Decoder",
                        isEncoder = false,
                        isHardwareAccelerated = isHardwareCodec(decoder)
                    )
                )
            }
        }
        return results
    }

    private fun isHardwareCodec(info: android.media.MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            val lower = info.name.lowercase(Locale.US)
            !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.")
        }
    }

    private fun extractDisplayName(sourceUri: String, isLocalFile: Boolean): String {
        if (isLocalFile) {
            runCatching {
                val uri = sourceUri.toUri()
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) {
                            val name = cursor.getString(nameIdx)
                            if (!name.isNullOrBlank()) return name
                        }
                    }
                }
            }
        }
        val cleanPath = sourceUri.substringBefore('?').substringAfterLast('/')
        return Uri.decode(cleanPath).ifBlank { "Bridged Stream" }
    }

    private fun detectContainer(url: String, mimeHeader: String): String {
        val lowerUrl = url.substringBefore('?').lowercase(Locale.US)
        val lowerMime = mimeHeader.lowercase(Locale.US)
        return when {
            lowerUrl.endsWith(".m3u8") || lowerMime.contains("mpegurl") -> "HLS"
            lowerUrl.endsWith(".mkv") || lowerMime.contains("matroska") -> "MKV"
            lowerUrl.endsWith(".webm") || lowerMime.contains("webm") -> "WEBM"
            lowerUrl.endsWith(".mp4") || lowerUrl.endsWith(".m4v") || lowerMime.contains("mp4") -> "MP4"
            lowerUrl.endsWith(".ts") || lowerMime.contains("mp2t") -> "TS"
            lowerUrl.endsWith(".avi") || lowerMime.contains("x-msvideo") -> "AVI"
            lowerUrl.endsWith(".mov") || lowerMime.contains("quicktime") -> "MOV"
            else -> "MP4"
        }
    }

    private fun inferVideoMimeFromName(url: String, title: String): String {
        val sample = "$url $title".lowercase(Locale.US)
        return when {
            sample.contains("x265") || sample.contains("hevc") || sample.contains("h265") -> "video/hevc"
            sample.contains("av1") -> "video/av01"
            sample.contains("vp9") || sample.endsWith(".webm") -> "video/x-vnd.on2.vp9"
            else -> "video/avc"
        }
    }

    private fun inferAudioMimeFromName(url: String, title: String): String {
        val sample = "$url $title".lowercase(Locale.US)
        return when {
            sample.contains("dts") -> "audio/vnd.dts"
            sample.contains("truehd") -> "audio/true-hd"
            sample.contains("eac3") || sample.contains("ddp") -> "audio/eac3"
            sample.contains("ac3") || sample.contains("dd5") -> "audio/ac3"
            sample.contains("flac") -> "audio/flac"
            sample.contains("opus") -> "audio/opus"
            else -> "audio/mp4a-latm"
        }
    }

    private fun MediaFormat.getIntOrZero(key: String): Int =
        if (containsKey(key)) getInteger(key) else 0

    private fun MediaFormat.getLongOrZero(key: String): Long =
        if (containsKey(key)) getLong(key) else 0L

    companion object {
        fun friendlyCodecName(mime: String): String {
            return when (mime.lowercase(Locale.US)) {
                "video/avc" -> "H.264"
                "video/hevc" -> "HEVC"
                "video/av01" -> "AV1"
                "video/x-vnd.on2.vp9" -> "VP9"
                "video/x-vnd.on2.vp8" -> "VP8"
                "audio/mp4a-latm" -> "AAC"
                "audio/ac3" -> "AC-3"
                "audio/eac3" -> "E-AC-3"
                "audio/vnd.dts" -> "DTS"
                "audio/true-hd" -> "TrueHD"
                "audio/opus" -> "Opus"
                "audio/flac" -> "FLAC"
                "audio/vorbis" -> "Vorbis"
                "audio/mpeg" -> "MP3"
                "application/vnd.apple.mpegurl" -> "HLS"
                else -> mime.substringAfter('/').uppercase(Locale.US).ifBlank { "AUTO" }
            }
        }

        fun mimeForContainer(container: String): String {
            return when (container.uppercase(Locale.US)) {
                "MP4" -> "video/mp4"
                "MKV" -> "video/x-matroska"
                "WEBM" -> "video/webm"
                "HLS" -> "application/vnd.apple.mpegurl"
                "TS" -> "video/mp2t"
                "MOV" -> "video/quicktime"
                else -> "video/mp4"
            }
        }
    }
}
