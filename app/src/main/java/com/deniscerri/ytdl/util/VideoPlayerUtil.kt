package com.deniscerri.ytdl.util

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.deniscerri.ytdl.playback.audio.EqualizerAudioProcessor
import com.deniscerri.ytdl.playback.audio.EqualizerStore
import kotlin.math.max

object VideoPlayerUtil {
    private const val MINIMUM_BUFFER_DURATION = 1000 * 5 //exo default is 50s

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun buildPlayer(
        context: Context,
        mediaSourceFactory: androidx.media3.exoplayer.source.MediaSource.Factory? = null,
        extensionsEnabled: Boolean = true,
        loadControlOverride: androidx.media3.exoplayer.LoadControl? = null,
        handleAudioFocus: Boolean = false,
        isVaultPlayer: Boolean = false,
        isVideoPlayback: () -> Boolean = { false },
    ) : ExoPlayer {
        EqualizerStore.init(context)
        val dataSourceFactory = DefaultDataSource.Factory(context)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val loadControl = loadControlOverride ?: DefaultLoadControl.Builder()
            // cache the last three minutes
            .setBackBuffer(1000 * 60 * 3, true)
            .setBufferDurationsMs(
                MINIMUM_BUFFER_DURATION,
                max(50 * 1000, MINIMUM_BUFFER_DURATION),
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .build()

        val equalizerProcessor = EqualizerAudioProcessor(
            isVaultPlayer = isVaultPlayer,
            isVideoPlayback = isVideoPlayback,
        )
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(equalizerProcessor))
                .build()
        }
            .setEnableDecoderFallback(true)
            // Only enable the compiled-in extension renderers (dav1d AV1 software
            // decoder) when this device has no hardware AV1 decoder. Hardware AV1
            // stays on MediaCodec; dav1d is purely the AV1 fallback.
            .setExtensionRendererMode(
                if (hasHardwareAv1Decoder() || !extensionsEnabled) {
                    DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                } else {
                    DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                }
            )

        return ExoPlayer.Builder(context, renderersFactory)
            .setUsePlatformDiagnostics(false)
            .setMediaSourceFactory(
                mediaSourceFactory ?: DefaultMediaSourceFactory(
                    dataSourceFactory,
                    Media3SeekMapFix.durationCompletingExtractorsFactory()
                )
            )
            .setTrackSelector(DefaultTrackSelector(context))
            .setHandleAudioBecomingNoisy(true)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, handleAudioFocus)
            .build()
            .apply {
                skipSilenceEnabled = false
                playbackParameters = PlaybackParameters(1f, 1.0f)
            }
    }

    /**
     * Returns true when the device exposes a hardware-accelerated AV1 decoder.
     * Software codecs (e.g. c2.android.av1.decoder / OMX.google.*) do not count,
     * so dav1d is still used as the AV1 path on such devices.
     */
    internal fun hasHardwareAv1Decoder(): Boolean {
        return try {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
                if (info.isEncoder) return@any false
                val supportsAv1 = info.supportedTypes.any {
                    it.equals(MimeTypes.VIDEO_AV1, ignoreCase = true)
                }
                if (!supportsAv1) return@any false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isHardwareAccelerated
                } else {
                    // Pre-Q has no isHardwareAccelerated(); fall back to the codec
                    // naming convention used by AOSP software decoders.
                    val name = info.name.lowercase()
                    !name.contains("software") && !name.contains("google") &&
                        !name.contains("sw.")
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Detects `MediaCodecVideoRenderer` failures (e.g. `OMX.qcom.video.decoder.avc` failing to
     * connect `NATIVE_WINDOW_API_MEDIA` onto a `TextureView` `SurfaceTexture` previously locked
     * by software `Libdav1dVideoRenderer` via `ANativeWindow_lock`).
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun isMediaCodecVideoRendererError(error: androidx.media3.common.PlaybackException): Boolean {
        if (error is androidx.media3.exoplayer.ExoPlaybackException &&
            error.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER
        ) {
            val renderer = error.rendererName.orEmpty()
            if (renderer.contains("MediaCodecVideo", ignoreCase = true)) return true
        }
        return error.message?.contains("MediaCodecVideoRenderer", ignoreCase = true) == true
    }

    /** Returns true when the currently selected video track is software-decoded AV1 (dav1d). */
    internal fun isUsingSoftwareAv1(tracks: androidx.media3.common.Tracks): Boolean {
        if (hasHardwareAv1Decoder()) return false
        return tracks.groups.any { group ->
            group.type == C.TRACK_TYPE_VIDEO &&
                group.isSelected &&
                (0 until group.length).any { idx ->
                    group.isTrackSelected(idx) &&
                        MimeTypes.VIDEO_AV1.equals(group.getTrackFormat(idx).sampleMimeType, ignoreCase = true)
                }
        }
    }

    /**
     * Returns whether `RESIZE_MODE_ZOOM` / `RESIZE_MODE_FILL` should be permitted for the given
     * screen orientation and video dimensions.
     *
     * In portrait, horizontal (`width >= height`) videos look aggressively cropped or vertically
     * distorted under Zoom/Fill, so only true vertical (`height > width`, e.g. 9:16) videos allow
     * Zoom/Fill in portrait. Landscape always permits all resize modes.
     */
    internal fun canUseZoomOrFillInOrientation(
        isPortrait: Boolean,
        videoWidth: Int,
        videoHeight: Int,
    ): Boolean {
        if (!isPortrait) return true
        if (videoWidth <= 0 || videoHeight <= 0) return false
        return videoHeight > videoWidth
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun resolveEffectiveResizeMode(
        requestedMode: Int,
        isPortrait: Boolean,
        videoWidth: Int,
        videoHeight: Int,
    ): Int {
        if (requestedMode == androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT) {
            return requestedMode
        }
        return if (canUseZoomOrFillInOrientation(isPortrait, videoWidth, videoHeight)) {
            requestedMode
        } else {
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    private val SENSITIVE_URI_REGEX = Regex("""\b(?:https?|file|content|vault|rtmps?|ftp)://\S+""", RegexOption.IGNORE_CASE)
    private val SENSITIVE_PATH_REGEX = Regex("""(?:/(?:storage|data|sdcard|mnt|proc|vendor|system|emulated|user)/[^\s,;:)"']+)""", RegexOption.IGNORE_CASE)
    private val SENSITIVE_UUID_REGEX = Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""")
    private val TRAILING_BRACKET_META_REGEX = Regex("""\s*\{[^}]*\}\s*$""")

    internal fun sanitizeTechnicalErrorText(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleaned = text
            .replace(SENSITIVE_URI_REGEX, "[uri]")
            .replace(SENSITIVE_PATH_REGEX, "[path]")
            .replace(SENSITIVE_UUID_REGEX, "[id]")
            .replace(TRAILING_BRACKET_META_REGEX, "")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', ':', '-', ';', ',')
        if (cleaned.isEmpty()) return null
        return if (cleaned.length > 120) cleaned.take(117).trimEnd() + "…" else cleaned
    }

    internal fun extractSanitizedPlaybackErrorDetail(cause: Throwable?): String? {
        val genericBase = setOf("source error", "playback error", "unexpected runtime error")
        var best: String? = null
        var cur: Throwable? = cause
        var depth = 0
        while (cur != null && depth < 8) {
            val candidate = sanitizeTechnicalErrorText(cur.message)
            if (candidate != null && candidate.lowercase() !in genericBase) {
                best = candidate
            } else if (best == null && cur !is RuntimeException) {
                best = cur.javaClass.simpleName.takeIf { it.isNotBlank() }
            }
            cur = cur.cause
            depth++
        }
        return best
    }

    internal fun extractSanitizedPlaybackErrorDetail(error: PlaybackException): String? =
        extractSanitizedPlaybackErrorDetail(error.cause)

    internal fun formatPlaybackErrorMessage(
        message: String?,
        errorCodeName: String?,
        cause: Throwable?,
    ): String {
        val base = sanitizeTechnicalErrorText(message) ?: "Playback error"
        val detail = extractSanitizedPlaybackErrorDetail(cause)
        val codeName = errorCodeName?.trim().orEmpty()
        return when {
            detail != null && !base.contains(detail, ignoreCase = true) -> "$base — $detail"
            detail == null && codeName.isNotBlank() &&
                !base.contains(codeName, ignoreCase = true) ->
                "$base ($codeName)"
            else -> base
        }
    }

    internal fun formatPlaybackErrorMessage(error: PlaybackException): String =
        formatPlaybackErrorMessage(error.message, error.errorCodeName, error.cause)
}
