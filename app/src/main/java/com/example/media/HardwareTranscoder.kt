package com.example.media

import android.content.Context
import android.media.MediaCodecInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.EncoderSelector
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppFragmentedMp4Muxer
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.example.data.BridgeRepository
import com.example.data.db.BridgedMediaEntity
import com.example.data.model.BridgeMediaStatus
import com.example.data.model.CodecFilterConfig
import com.example.data.model.SocTweakMode
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class ActiveTranscodeJob(
    val mediaId: String,
    val title: String,
    val progressPercent: Int,
    val modeLabel: String,
    val isDirtyFrag: Boolean = false
)

@OptIn(UnstableApi::class)
class HardwareTranscoder(
    private val context: Context,
    private val repository: BridgeRepository,
    private val diskRangeCache: DiskRangeCache,
    private val socPerformanceMonitor: SocPerformanceMonitor
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var activeTransformer: Transformer? = null
    private var activeMediaId: String? = null
    private var progressRunnable: Runnable? = null

    private val detectedSoc get() = socPerformanceMonitor.detectedSoc

    private val _activeJob = MutableStateFlow<ActiveTranscodeJob?>(null)
    val activeJob: StateFlow<ActiveTranscodeJob?> = _activeJob.asStateFlow()

    @OptIn(UnstableApi::class)
    fun startTranscode(
        media: BridgedMediaEntity,
        config: CodecFilterConfig,
        forceFullTranscode: Boolean = false,
        onFinished: ((Boolean, String) -> Unit)? = null
    ) {
        mainHandler.post {
            cancelActiveInternal()

            val finalFile = diskRangeCache.outputFileForMedia(media.id)
            val dirtyFragFile = diskRangeCache.dirtyFragFileForMedia(media.id)
            val tempFile = if (config.enableDirtyFrag) {
                dirtyFragFile
            } else {
                File(diskRangeCache.transcodedDir, "${media.id}.tmp.mp4")
            }
            if (tempFile.exists()) tempFile.delete()
            if (dirtyFragFile.exists()) dirtyFragFile.delete()
            if (finalFile.exists()) finalFile.delete()

            val shouldTranscodeVideo = forceFullTranscode || media.needsVideoTranscode ||
                (config.maxOutputHeight > 0 && media.height > config.maxOutputHeight)
            val shouldTranscodeAudio = forceFullTranscode || media.needsAudioTranscode ||
                config.transcodeIncompatibleAudioToAac

            val effectiveSoc = SocDetector.resolveEffectiveSoc(config.socTweakMode, detectedSoc)
            val telemetry = socPerformanceMonitor.telemetry.value
            val siliconTag = when {
                config.useSoftwareEncoder -> "SW C2"
                effectiveSoc == SocTweakMode.SNAPDRAGON -> "Snapdragon Venus"
                effectiveSoc == SocTweakMode.EXYNOS -> "Exynos MFC"
                else -> "HW Auto"
            }
            val useHdrToneMap = shouldTranscodeVideo &&
                config.hdrToSdrToneMapEnabled &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val hdrTag = if (useHdrToneMap) " · HDR→SDR" else ""
            val muxTag = if (config.enableDirtyFrag) "Dirty Frag" else "Clean MP4"
            val coreMode = when {
                shouldTranscodeVideo && shouldTranscodeAudio -> "H.264 + AAC"
                shouldTranscodeVideo -> "Video -> H.264"
                shouldTranscodeAudio -> "Copy Video + AAC"
                else -> "Fast Remux"
            }
            val modeLabel = "$siliconTag · $coreMode$hdrTag · $muxTag"

            activeMediaId = media.id
            _activeJob.value = ActiveTranscodeJob(
                mediaId = media.id,
                title = media.title,
                progressPercent = 1,
                modeLabel = modeLabel,
                isDirtyFrag = config.enableDirtyFrag
            )
            ioScope.launch {
                repository.updateTranscodeProgress(
                    id = media.id,
                    status = BridgeMediaStatus.TRANSCODING.name,
                    progress = 1,
                    errorMessage = null
                )
            }

            try {
                val inputUri = media.sourceUri.toUri()
                val mediaItem = MediaItem.fromUri(inputUri)

                val videoEffects = if (shouldTranscodeVideo && config.maxOutputHeight > 0 &&
                    (media.height == 0 || media.height > config.maxOutputHeight)
                ) {
                    listOf(Presentation.createForHeight(config.maxOutputHeight))
                } else {
                    emptyList()
                }

                val editedMediaItem = EditedMediaItem.Builder(mediaItem)
                    .setEffects(Effects(emptyList(), videoEffects))
                    .build()

                val videoSettings = buildVendorVideoEncoderSettings(
                    config = config,
                    effectiveSoc = effectiveSoc,
                    operatingRateFps = telemetry.effectiveCodecOperatingRateFps
                )
                val encoderSelector = buildVendorEncoderSelector(config, effectiveSoc)

                val encoderFactory = DefaultEncoderFactory.Builder(context)
                    .setVideoEncoderSelector(encoderSelector)
                    .setRequestedVideoEncoderSettings(videoSettings)
                    .setEnableFallback(true)
                    .build()

                val muxerFactory = if (config.enableDirtyFrag) {
                    InAppFragmentedMp4Muxer.Factory()
                } else {
                    InAppMp4Muxer.Factory()
                }

                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        stopProgressPolling()
                        val moved = tempFile.exists() && tempFile.renameTo(finalFile)
                        val resultFile = if (moved) finalFile else tempFile
                        val finalSize = if (resultFile.exists()) resultFile.length() else exportResult.fileSizeBytes
                        activeTransformer = null
                        activeMediaId = null
                        _activeJob.value = null
                        ioScope.launch {
                            repository.markTranscodeCompleted(
                                id = media.id,
                                status = BridgeMediaStatus.TRANSCODED_READY.name,
                                outputPath = resultFile.absolutePath,
                                outputBytes = finalSize
                            )
                        }
                        onFinished?.invoke(
                            true,
                            "TV-ready ${if (config.enableDirtyFrag) "fMP4" else "MP4"} (${finalSize / (1024 * 1024)} MB · $siliconTag)"
                        )
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        stopProgressPolling()
                        if (!config.enableDirtyFrag && tempFile.exists()) {
                            tempFile.delete()
                        }
                        activeTransformer = null
                        activeMediaId = null
                        _activeJob.value = null
                        val reason = exportException.message ?: "Codec error (${exportException.errorCodeName})"
                        ioScope.launch {
                            repository.updateTranscodeProgress(
                                id = media.id,
                                status = BridgeMediaStatus.ERROR.name,
                                progress = 0,
                                errorMessage = reason
                            )
                        }
                        onFinished?.invoke(false, reason)
                    }
                }

                val builder = Transformer.Builder(context)
                    .setEncoderFactory(encoderFactory)
                    .setMuxerFactory(muxerFactory)
                    .addListener(listener)

                if (shouldTranscodeVideo) {
                    builder.setVideoMimeType(MimeTypes.VIDEO_H264)
                }
                if (shouldTranscodeAudio) {
                    builder.setAudioMimeType(MimeTypes.AUDIO_AAC)
                }

                val transformer = builder.build()
                activeTransformer = transformer
                if (useHdrToneMap) {
                    val sequence = EditedMediaItemSequence.withAudioAndVideoFrom(listOf(editedMediaItem))
                    val composition = Composition.Builder(listOf(sequence))
                        .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                        .build()
                    transformer.start(composition, tempFile.absolutePath)
                } else {
                    transformer.start(editedMediaItem, tempFile.absolutePath)
                }
                startProgressPolling(transformer, media.id, media.title, modeLabel, config.enableDirtyFrag)
            } catch (e: Exception) {
                stopProgressPolling()
                activeTransformer = null
                activeMediaId = null
                _activeJob.value = null
                val msg = e.message ?: "Unable to initialize Media3 Transformer"
                ioScope.launch {
                    repository.updateTranscodeProgress(
                        id = media.id,
                        status = BridgeMediaStatus.ERROR.name,
                        progress = 0,
                        errorMessage = msg
                    )
                }
                onFinished?.invoke(false, msg)
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildVendorVideoEncoderSettings(
        config: CodecFilterConfig,
        effectiveSoc: SocTweakMode,
        operatingRateFps: Int
    ): VideoEncoderSettings {
        val bitrateBps = config.targetVideoBitrateMbps * 1_000_000
        val builder = VideoEncoderSettings.Builder()
            .setBitrate(bitrateBps)

        val resolvedOperatingRate = if (config.turboCodecOperatingRate) {
            operatingRateFps.coerceIn(24, 120)
        } else {
            VideoEncoderSettings.NO_VALUE
        }

        when {
            config.useSoftwareEncoder -> {
                builder
                    .setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    .setiFrameIntervalSeconds(2.0f)
                    .setEncodingProfileLevel(
                        MediaCodecInfo.CodecProfileLevel.AVCProfileMain,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel41
                    )
            }

            effectiveSoc == SocTweakMode.EXYNOS -> {
                // Exynos MFC safe profile: CBR avoids spikes, Main L4.1 avoids B-frame/Tizen 2.4 glitches,
                // thermal-paced operating rate prevents Exynos MFC heat bursts
                builder
                    .setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    .setiFrameIntervalSeconds(1.0f)
                    .setEncoderPerformanceParameters(resolvedOperatingRate, 0)
                    .setEncodingProfileLevel(
                        MediaCodecInfo.CodecProfileLevel.AVCProfileMain,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel41
                    )
            }

            effectiveSoc == SocTweakMode.SNAPDRAGON -> {
                // Qualcomm Venus hardware encoder: High L4.1 + VBR + 2s GOP + turbo operating rate (thermal-paced)
                builder
                    .setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    .setiFrameIntervalSeconds(2.0f)
                    .setEncoderPerformanceParameters(resolvedOperatingRate, 0)
                    .setEncodingProfileLevel(
                        MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel41
                    )
            }

            else -> {
                builder
                    .setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    .setiFrameIntervalSeconds(2.0f)
                    .setEncoderPerformanceParameters(resolvedOperatingRate, 0)
                    .setEncodingProfileLevel(
                        MediaCodecInfo.CodecProfileLevel.AVCProfileMain,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel41
                    )
            }
        }
        return builder.build()
    }

    @OptIn(UnstableApi::class)
    private fun buildVendorEncoderSelector(
        config: CodecFilterConfig,
        effectiveSoc: SocTweakMode
    ): EncoderSelector {
        return EncoderSelector { mimeType ->
            val available = EncoderSelector.DEFAULT.selectEncoderInfos(mimeType)
            if (available.isEmpty()) return@EncoderSelector available

            val prioritized = when {
                config.useSoftwareEncoder -> {
                    val sw = available.filter { SocDetector.isSoftwareCodec(it.name) }
                    if (sw.isNotEmpty()) sw + available.filterNot { SocDetector.isSoftwareCodec(it.name) } else available
                }

                effectiveSoc == SocTweakMode.SNAPDRAGON -> {
                    val qcom = available.filter { SocDetector.isSnapdragonCodec(it.name) }
                    if (qcom.isNotEmpty()) qcom + available.filterNot { SocDetector.isSnapdragonCodec(it.name) } else available
                }

                effectiveSoc == SocTweakMode.EXYNOS -> {
                    val exynos = available.filter { SocDetector.isExynosCodec(it.name) }
                    if (exynos.isNotEmpty()) exynos + available.filterNot { SocDetector.isExynosCodec(it.name) } else available
                }

                else -> available
            }
            ImmutableList.copyOf(prioritized)
        }
    }

    fun cancelActiveTranscode() {
        mainHandler.post {
            val cancelledId = activeMediaId
            cancelActiveInternal()
            if (cancelledId != null) {
                ioScope.launch {
                    repository.updateTranscodeProgress(
                        id = cancelledId,
                        status = BridgeMediaStatus.PROBED.name,
                        progress = 0,
                        errorMessage = "Transcode cancelled by user"
                    )
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun startProgressPolling(
        transformer: Transformer,
        mediaId: String,
        title: String,
        modeLabel: String,
        isDirtyFrag: Boolean
    ) {
        val holder = ProgressHolder()
        val runnable = object : Runnable {
            override fun run() {
                if (activeTransformer !== transformer) return
                val state = transformer.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    val pct = holder.progress.coerceIn(1, 99)
                    _activeJob.value = ActiveTranscodeJob(mediaId, title, pct, modeLabel, isDirtyFrag)
                    ioScope.launch {
                        repository.updateTranscodeProgress(
                            id = mediaId,
                            status = BridgeMediaStatus.TRANSCODING.name,
                            progress = pct
                        )
                    }
                }
                if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    mainHandler.postDelayed(this, 450L)
                }
            }
        }
        progressRunnable = runnable
        mainHandler.postDelayed(runnable, 450L)
    }

    private fun stopProgressPolling() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
    }

    private fun cancelActiveInternal() {
        stopProgressPolling()
        runCatching { activeTransformer?.cancel() }
        activeTransformer = null
        activeMediaId = null
        _activeJob.value = null
    }
}
