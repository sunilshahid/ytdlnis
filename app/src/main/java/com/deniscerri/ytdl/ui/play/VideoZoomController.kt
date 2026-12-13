package com.deniscerri.ytdl.ui.play

import android.view.View
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.abs

/**
 * Smooth GPU-accelerated zoom & pan controller for `PlayerView` (`TextureView` inside
 * `exo_content_frame`).
 *
 * - Supports focal-point 2-finger pinch zoom onto any spot of the video.
 * - Supports single-finger panning while zoomed (`scale > 1.01f`).
 * - Supports one-handed "tap any spot to zoom" (`zoomToPoint`) and symmetric `centerZoom()`.
 * - Keeps subtitles unscaled and unclipped because `centeredSubtitleView` is mounted directly on
 *   `PlayerView`, outside `exo_content_frame`.
 */
@UnstableApi
class VideoZoomController(
    private val onStateChanged: (scale: Float, isCentered: Boolean) -> Unit = { _, _ -> },
) {
    private var playerView: PlayerView? = null
    private var contentFrame: AspectRatioFrameLayout? = null

    var scale: Float = MIN_SCALE
        private set
    private var tx: Float = 0f
    private var ty: Float = 0f

    private var lastFocusX: Float = 0f
    private var lastFocusY: Float = 0f

    val isZoomed: Boolean
        get() = scale > ZOOMED_THRESHOLD

    val isCentered: Boolean
        get() = abs(tx) <= 4f && abs(ty) <= 4f

    fun attach(view: PlayerView) {
        playerView = view
        contentFrame = view.findViewById(androidx.media3.ui.R.id.exo_content_frame)
        applyTransform()
    }

    /**
     * Re-applies exact video aspect ratio to `exo_content_frame` so `RESIZE_MODE_FIT` /
     * `RESIZE_MODE_ZOOM` never stretch horizontally after rotation, PiP return, or player rebind.
     */
    fun syncAspectRatio(videoSize: VideoSize?) {
        val frame = contentFrame ?: return
        val size = videoSize ?: return
        if (size.width <= 0 || size.height <= 0) return
        val ratio = (size.width * size.pixelWidthHeightRatio) / size.height.toFloat()
        if (ratio.isFinite() && ratio > 0f) {
            frame.setAspectRatio(ratio)
        }
    }

    fun onPinchBegin(focusX: Float, focusY: Float) {
        lastFocusX = focusX
        lastFocusY = focusY
    }

    /**
     * Scales smoothly around the pinch focal point `(focusX, focusY)` (in `PlayerView` coordinates)
     * while following simultaneous two-finger pan movement.
     */
    fun onPinchScale(scaleFactor: Float, focusX: Float, focusY: Float) {
        val frame = contentFrame ?: return
        val pv = playerView ?: return
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return

        val oldScale = scale
        val newScale = (oldScale * scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)

        val focusInFrameX = focusX - frame.left
        val focusInFrameY = focusY - frame.top
        val cx = frame.width / 2f
        val cy = frame.height / 2f

        val ratio = if (oldScale > 0f) newScale / oldScale else 1f
        val panDeltaX = focusX - lastFocusX
        val panDeltaY = focusY - lastFocusY
        lastFocusX = focusX
        lastFocusY = focusY

        tx = tx + (focusInFrameX - cx - tx) * (1f - ratio) + panDeltaX
        ty = ty + (focusInFrameY - cy - ty) * (1f - ratio) + panDeltaY
        scale = newScale

        clampTranslation(pv, frame)
        applyTransform()
    }

    fun onPinchEnd() {
        if (scale < SNAP_TO_RESET_THRESHOLD) {
            reset()
        } else {
            reclamp()
        }
    }

    fun panBy(dx: Float, dy: Float) {
        if (!isZoomed) return
        val frame = contentFrame ?: return
        val pv = playerView ?: return
        tx += dx
        ty += dy
        clampTranslation(pv, frame)
        applyTransform()
    }

    /**
     * Zooms directly onto an arbitrary point `(x, y)` in `PlayerView` coordinates so that spot
     * becomes centered in the viewport.
     */
    fun zoomToPoint(x: Float, y: Float, targetScale: Float = DEFAULT_SPOT_SCALE) {
        val frame = contentFrame ?: return
        val pv = playerView ?: return
        val clampedScale = targetScale.coerceIn(MIN_SCALE, MAX_SCALE)
        val cx = frame.width / 2f
        val cy = frame.height / 2f

        val tapInFrameX = x - frame.left
        val tapInFrameY = y - frame.top
        // Convert screen tap back to unscaled content offset around center
        val contentOffsetX = (tapInFrameX - cx - tx) / scale
        val contentOffsetY = (tapInFrameY - cy - ty) / scale

        scale = clampedScale
        // Place that content point at the center of the frame
        tx = -contentOffsetX * scale
        ty = -contentOffsetY * scale

        clampTranslation(pv, frame)
        applyTransform()
    }

    /**
     * Symmetric center zoom:
     * - From 1.0x → zooms cleanly to 2.0x centered.
     * - If zoomed off-center → recenters smoothly at current scale.
     * - If already centered → cycles 2.0x → 3.0x → 1.0x.
     */
    fun centerZoom() {
        val frame = contentFrame ?: return
        val pv = playerView ?: return
        when {
            !isZoomed -> {
                scale = DEFAULT_CENTER_SCALE
                tx = 0f
                ty = 0f
            }
            !isCentered -> {
                tx = 0f
                ty = 0f
            }
            scale < 2.85f -> {
                scale = 3.0f
                tx = 0f
                ty = 0f
            }
            else -> {
                scale = MIN_SCALE
                tx = 0f
                ty = 0f
            }
        }
        clampTranslation(pv, frame)
        applyTransform()
    }

    fun zoomByStep(delta: Float) {
        val frame = contentFrame ?: return
        val pv = playerView ?: return
        val oldScale = scale
        val newScale = (oldScale + delta).coerceIn(MIN_SCALE, MAX_SCALE)
        if (newScale < SNAP_TO_RESET_THRESHOLD) {
            reset()
            return
        }
        val ratio = newScale / oldScale
        scale = newScale
        tx *= ratio
        ty *= ratio
        clampTranslation(pv, frame)
        applyTransform()
    }

    fun reset() {
        scale = MIN_SCALE
        tx = 0f
        ty = 0f
        applyTransform()
    }

    fun reclamp() {
        val frame = contentFrame ?: return
        val pv = playerView ?: return
        if (!isZoomed) {
            tx = 0f
            ty = 0f
        } else {
            clampTranslation(pv, frame)
        }
        applyTransform()
    }

    private fun clampTranslation(pv: PlayerView, frame: View) {
        val contentW = frame.width.toFloat()
        val contentH = frame.height.toFloat()
        if (contentW <= 0f || contentH <= 0f) return

        val viewW = pv.width.toFloat().takeIf { it > 0f } ?: contentW
        val viewH = pv.height.toFloat().takeIf { it > 0f } ?: contentH

        val scaledW = contentW * scale
        val scaledH = contentH * scale

        val maxTx = ((scaledW - viewW) / 2f).coerceAtLeast(0f)
        val maxTy = ((scaledH - viewH) / 2f).coerceAtLeast(0f)

        tx = tx.coerceIn(-maxTx, maxTx)
        ty = ty.coerceIn(-maxTy, maxTy)
    }

    private fun applyTransform() {
        val frame = contentFrame
        if (frame != null) {
            if (frame.width > 0 && frame.height > 0) {
                frame.pivotX = frame.width / 2f
                frame.pivotY = frame.height / 2f
            }
            frame.scaleX = scale
            frame.scaleY = scale
            frame.translationX = tx
            frame.translationY = ty
        }
        onStateChanged(scale, isCentered)
    }

    companion object {
        const val MIN_SCALE = 1.0f
        const val MAX_SCALE = 5.0f
        private const val ZOOMED_THRESHOLD = 1.01f
        private const val SNAP_TO_RESET_THRESHOLD = 1.04f
        private const val DEFAULT_CENTER_SCALE = 2.0f
        private const val DEFAULT_SPOT_SCALE = 2.5f
    }
}
