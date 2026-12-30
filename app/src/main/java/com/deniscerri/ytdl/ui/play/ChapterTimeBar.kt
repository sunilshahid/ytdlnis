package com.deniscerri.ytdl.ui.play

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.annotation.ColorInt
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import com.deniscerri.ytdl.playback.chapters.SponsorBlockCategory
import com.deniscerri.ytdl.playback.chapters.SponsorSegment
import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * [DefaultTimeBar] enhanced with:
 * - All 10 Material 3 Expressive animated seekbar track styles & 7 morphing playhead shapes
 *   rendered identically via [SeekbarCanvasRenderer],
 * - Crisp YouTube-style physical chapter gap notches (carved strictly into the track, never
 *   slicing through the playhead thumb),
 * - Smooth active-chapter vertical expansion while scrubbing,
 * - Highlighted SponsorBlock segment overlays in ReVanced Extended category colors,
 * - Zero idle battery drain: the 60 fps frame ticker automatically suspends whenever player
 *   controls are hidden or playback is paused & settled.
 */
@OptIn(UnstableApi::class)
class ChapterTimeBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : DefaultTimeBar(context, attrs, defStyleAttr) {

    private data class SponsorRange(
        val startFrac: Float,
        val endFrac: Float,
        val color: Int,
        val isPointMarker: Boolean
    )

    private val density = resources.displayMetrics.density
    private val notchWidthPx = 2.0f * density
    private val notchCutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        // Soft translucent carve (removes ~76% track opacity so the video softly shines through)
        color = Color.argb(195, 0, 0, 0)
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }

    private val barHeightPx: Float
    private val barGravity: Int
    @ColorInt private var playedColorValue: Int
    @ColorInt private var unplayedColorValue: Int
    @ColorInt private var bufferedColorValue: Int
    @ColorInt private var scrubberColorValue: Int
    private val scrubberRadiusPx: Float
    private val scrubberDraggedRadiusPx: Float

    private val segmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sponsorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val seekbarRenderer = SeekbarCanvasRenderer()

    private var seekbarStyle: SeekbarStyleConfig = SeekbarStyleConfig.DEFAULT_VIDEO
    private var chapterFractions = FloatArray(0)
    private var sponsorRanges: List<SponsorRange> = emptyList()
    private var trackedPositionMs = 0L
    private var trackedBufferedMs = 0L
    private var trackedDurationMs = 0L
    private var scrubActive = false
    private var scrubFraction = -1f
    private var lastScrubFraction = -1f
    private var scrubVelocity = 0f
    private var expandFraction = 0f
    private var expandAnimator: ValueAnimator? = null

    private var playbackActive = false
    private var playBlend = 0f
    private var scrubBlend = 0f
    private var animTimeSec = 0f
    private var lastTickUptimeMs = 0L
    private var tickerRunning = false

    private val frameTickRunnable = object : Runnable {
        override fun run() {
            tickerRunning = false
            if (!isAttachedToWindow || !isShown) return

            val now = SystemClock.uptimeMillis()
            val dt = if (lastTickUptimeMs > 0L) {
                ((now - lastTickUptimeMs) / 1000f).coerceIn(0f, 0.05f)
            } else {
                0.016f
            }
            lastTickUptimeMs = now

            val targetPlay = if (playbackActive) 1f else 0f
            val targetScrub = if (scrubActive) 1f else 0f
            playBlend = moveToward(playBlend, targetPlay, dt * 5.2f)
            scrubBlend = moveToward(scrubBlend, targetScrub, dt * 7.5f)
            if (!scrubActive) {
                scrubVelocity *= 0.82f
                if (abs(scrubVelocity) < 0.01f) scrubVelocity = 0f
            }
            if (playBlend > 0.005f || scrubBlend > 0.005f) {
                animTimeSec += dt * (0.35f + 0.65f * maxOf(playBlend, scrubBlend))
            }

            invalidate()

            val needsMoreFrames = playbackActive ||
                scrubActive ||
                abs(playBlend - targetPlay) > 0.005f ||
                abs(scrubBlend - targetScrub) > 0.005f ||
                abs(scrubVelocity) > 0.01f
            if (needsMoreFrames) {
                scheduleNextTick()
            } else {
                lastTickUptimeMs = 0L
            }
        }
    }

    init {
        val styled = context.obtainStyledAttributes(
            attrs,
            androidx.media3.ui.R.styleable.DefaultTimeBar,
            defStyleAttr,
            0
        )
        barHeightPx = styled.getDimension(
            androidx.media3.ui.R.styleable.DefaultTimeBar_bar_height,
            3.5f * density
        )
        barGravity = styled.getInt(
            androidx.media3.ui.R.styleable.DefaultTimeBar_bar_gravity,
            DefaultTimeBar.BAR_GRAVITY_CENTER
        )
        playedColorValue = styled.getColor(
            androidx.media3.ui.R.styleable.DefaultTimeBar_played_color,
            Color.parseColor("#2196F3")
        )
        unplayedColorValue = styled.getColor(
            androidx.media3.ui.R.styleable.DefaultTimeBar_unplayed_color,
            Color.parseColor("#40FFFFFF")
        )
        bufferedColorValue = styled.getColor(
            androidx.media3.ui.R.styleable.DefaultTimeBar_buffered_color,
            Color.parseColor("#66FFFFFF")
        )
        scrubberColorValue = styled.getColor(
            androidx.media3.ui.R.styleable.DefaultTimeBar_scrubber_color,
            playedColorValue
        )
        scrubberRadiusPx = styled.getDimension(
            androidx.media3.ui.R.styleable.DefaultTimeBar_scrubber_enabled_size,
            12f * density
        ) / 2f
        scrubberDraggedRadiusPx = styled.getDimension(
            androidx.media3.ui.R.styleable.DefaultTimeBar_scrubber_dragged_size,
            16f * density
        ) / 2f
        styled.recycle()
    }

    override fun setPlayedColor(@ColorInt playedColor: Int) {
        playedColorValue = playedColor
        super.setPlayedColor(playedColor)
        invalidate()
    }

    override fun setUnplayedColor(@ColorInt unplayedColor: Int) {
        unplayedColorValue = unplayedColor
        super.setUnplayedColor(unplayedColor)
        invalidate()
    }

    override fun setBufferedColor(@ColorInt bufferedColor: Int) {
        bufferedColorValue = bufferedColor
        super.setBufferedColor(bufferedColor)
        invalidate()
    }

    override fun setScrubberColor(@ColorInt scrubberColor: Int) {
        scrubberColorValue = scrubberColor
        super.setScrubberColor(scrubberColor)
        invalidate()
    }

    fun setSeekbarStyle(style: SeekbarStyleConfig) {
        if (seekbarStyle == style) return
        seekbarStyle = style
        invalidate()
        maybeStartTicker()
    }

    fun setPlaybackActive(active: Boolean) {
        if (playbackActive == active) return
        playbackActive = active
        maybeStartTicker()
    }

    override fun setPosition(position: Long) {
        trackedPositionMs = position.coerceAtLeast(0L)
        super.setPosition(position)
    }

    override fun setBufferedPosition(bufferedPosition: Long) {
        trackedBufferedMs = bufferedPosition.coerceAtLeast(0L)
        super.setBufferedPosition(bufferedPosition)
    }

    override fun setDuration(duration: Long) {
        trackedDurationMs = duration.coerceAtLeast(0L)
        super.setDuration(duration)
    }

    /** Updates chapter start boundary notches. Cheap no-op when unchanged. */
    fun setChapterStarts(startsMs: List<Long>, durationMs: Long) {
        val fractions = if (durationMs > 0L) {
            startsMs.asSequence()
                .filter { it > 0L && it < durationMs }
                .map { it.toFloat() / durationMs.toFloat() }
                .distinct()
                .sorted()
                .toList()
        } else {
            emptyList()
        }
        val next = fractions.toFloatArray()
        if (next.contentEquals(chapterFractions)) return
        chapterFractions = next
        invalidate()
    }

    /** Updates SponsorBlock highlight bands drawn directly over the seekbar track. */
    fun setSponsorSegments(segments: List<SponsorSegment>, durationMs: Long) {
        val next = if (durationMs > 0L && segments.isNotEmpty()) {
            segments.mapNotNull { seg ->
                val start = (seg.startTimeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                val end = (seg.endTimeMs.toFloat() / durationMs.toFloat()).coerceIn(start, 1f)
                val isHighlightDot = seg.category == SponsorBlockCategory.POI_HIGHLIGHT &&
                    (seg.endTimeMs - seg.startTimeMs) < 1500L
                if (!isHighlightDot && end <= start && seg.category != SponsorBlockCategory.POI_HIGHLIGHT) {
                    return@mapNotNull null
                }
                SponsorRange(
                    startFrac = start,
                    endFrac = end,
                    color = seg.category.colorArgb,
                    isPointMarker = isHighlightDot || end <= start
                )
            }
        } else {
            emptyList()
        }
        if (next == sponsorRanges) return
        sponsorRanges = next
        invalidate()
    }

    /**
     * Tracks scrub state so the active chapter under the thumb swells cleanly (YouTube behavior)
     * and expressive styles react immediately to drag speed.
     */
    fun setScrubState(isScrubbing: Boolean, positionMs: Long, durationMs: Long) {
        val nextFrac = if (isScrubbing && durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            -1f
        }
        val stateChanged = scrubActive != isScrubbing
        val moved = abs(nextFrac - scrubFraction) > 0.001f
        if (isScrubbing && lastScrubFraction >= 0f && nextFrac >= 0f) {
            scrubVelocity = ((nextFrac - lastScrubFraction) * 32f).coerceIn(-1f, 1f)
        }
        lastScrubFraction = nextFrac
        scrubActive = isScrubbing
        scrubFraction = nextFrac

        if (stateChanged) {
            animateExpansion(if (isScrubbing) 1f else 0f)
            maybeStartTicker()
        } else if (moved) {
            invalidate()
            maybeStartTicker()
        }
    }

    private fun animateExpansion(target: Float) {
        expandAnimator?.cancel()
        if (abs(expandFraction - target) < 0.01f) {
            expandFraction = target
            invalidate()
            return
        }
        expandAnimator = ValueAnimator.ofFloat(expandFraction, target).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                expandFraction = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun maybeStartTicker() {
        if (!isAttachedToWindow || !isShown) return
        val targetPlay = if (playbackActive) 1f else 0f
        val targetScrub = if (scrubActive) 1f else 0f
        val shouldTick = playbackActive ||
            scrubActive ||
            abs(playBlend - targetPlay) > 0.005f ||
            abs(scrubBlend - targetScrub) > 0.005f
        if (shouldTick && !tickerRunning) {
            lastTickUptimeMs = SystemClock.uptimeMillis()
            scheduleNextTick()
        }
    }

    private fun scheduleNextTick() {
        if (tickerRunning) return
        tickerRunning = true
        postOnAnimation(frameTickRunnable)
    }

    private fun stopTicker() {
        tickerRunning = false
        lastTickUptimeMs = 0L
        removeCallbacks(frameTickRunnable)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        maybeStartTicker()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE && isShown) {
            maybeStartTicker()
        } else {
            stopTicker()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && isShown) {
            maybeStartTicker()
        } else {
            stopTicker()
        }
    }

    override fun onDetachedFromWindow() {
        stopTicker()
        expandAnimator?.cancel()
        expandAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val left = (paddingLeft + scrubberDraggedRadiusPx).coerceAtMost(width * 0.45f)
        val right = (width - paddingRight - scrubberDraggedRadiusPx).coerceAtLeast(left + 1f)
        val usableWidth = (right - left).coerceAtLeast(1f)
        val centerY = if (barGravity == DefaultTimeBar.BAR_GRAVITY_BOTTOM) {
            height - paddingBottom - barHeightPx / 2f
        } else {
            height / 2f
        }

        val activeFrac = when {
            scrubActive && scrubFraction >= 0f -> scrubFraction
            trackedDurationMs > 0L -> (trackedPositionMs.toFloat() / trackedDurationMs.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
        val bufferedFrac = if (trackedDurationMs > 0L) {
            (trackedBufferedMs.toFloat() / trackedDurationMs.toFloat()).coerceIn(activeFrac, 1f)
        } else {
            activeFrac
        }

        val hasChapters = chapterFractions.isNotEmpty()
        val baseHalfHeight = barHeightPx / 2f
        val expandedHalf = baseHalfHeight * (1f + 1.35f * expandFraction)

        // Open an offscreen layer only when physical chapter notch cuts need DST_OUT carving.
        val layerSaveCount = if (hasChapters) {
            canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        } else {
            -1
        }

        // 1. Render the selected Material 3 Expressive track animation
        seekbarRenderer.drawTrack(
            canvas = canvas,
            left = left,
            right = right,
            centerY = centerY,
            barHeightPx = barHeightPx,
            density = density,
            progress = activeFrac,
            bufferedProgress = bufferedFrac,
            style = seekbarStyle.trackStyle,
            playedColor = playedColorValue,
            unplayedColor = unplayedColorValue,
            bufferedColor = bufferedColorValue,
            timeSec = animTimeSec,
            playBlend = playBlend,
            scrubBlend = scrubBlend,
            scrubVelocity = scrubVelocity,
        )

        // 2. Expand the chapter currently under the scrubbing thumb (YouTube-style scrub focus).
        var activeChapterStart = -1f
        var activeChapterEnd = -1f
        if (expandFraction > 0.01f && scrubFraction >= 0f && hasChapters) {
            var prev = 0f
            for (boundary in chapterFractions) {
                if (scrubFraction < boundary) {
                    activeChapterStart = prev
                    activeChapterEnd = boundary
                    break
                }
                prev = boundary
            }
            if (activeChapterStart < 0f) {
                activeChapterStart = chapterFractions.last()
                activeChapterEnd = 1f
            }
            val segLeft = left + usableWidth * activeChapterStart
            val segRight = left + usableWidth * activeChapterEnd
            val thumbX = left + usableWidth * scrubFraction
            val playedRight = thumbX.coerceIn(segLeft, segRight)

            if (playedRight > segLeft) {
                segmentPaint.color = playedColorValue
                canvas.drawRect(
                    segLeft,
                    centerY - expandedHalf,
                    playedRight,
                    centerY + expandedHalf,
                    segmentPaint
                )
            }
            if (segRight > playedRight) {
                segmentPaint.color = Color.argb(135, 255, 255, 255)
                canvas.drawRect(
                    playedRight,
                    centerY - expandedHalf,
                    segRight,
                    centerY + expandedHalf,
                    segmentPaint
                )
            }
        }

        // 3. Highlight SponsorBlock segments & Highlight point markers in exact category colors.
        sponsorRanges.forEach { range ->
            val segLeft = left + usableWidth * range.startFrac
            val overlapsExpanded = expandFraction > 0.01f &&
                activeChapterStart >= 0f &&
                range.endFrac >= activeChapterStart &&
                range.startFrac <= activeChapterEnd
            val halfH = if (overlapsExpanded) expandedHalf else baseHalfHeight
            sponsorPaint.color = range.color
            if (range.isPointMarker) {
                val radius = (halfH + 2.2f * density).coerceAtLeast(3.5f * density)
                canvas.drawCircle(segLeft, centerY, radius, sponsorPaint)
            } else {
                val segRight = (left + usableWidth * range.endFrac).coerceAtLeast(segLeft + 2f * density)
                canvas.drawRect(segLeft, centerY - halfH, segRight, centerY + halfH, sponsorPaint)
            }
        }

        // 4. Carve soft translucent cuts strictly inside the seekbar height.
        val thumbX = left + usableWidth * activeFrac
        if (hasChapters) {
            val halfWidth = notchWidthPx / 2f
            val thumbGuardPx = (if (scrubActive) scrubberDraggedRadiusPx else scrubberRadiusPx) + halfWidth + 0.5f * density

            chapterFractions.forEach { fraction ->
                val centerX = left + usableWidth * fraction
                if (abs(centerX - thumbX) < thumbGuardPx) return@forEach
                val touchesExpanded = expandFraction > 0.01f &&
                    (abs(fraction - activeChapterStart) < 0.0001f || abs(fraction - activeChapterEnd) < 0.0001f)
                val cutHalfHeight = if (touchesExpanded) expandedHalf else baseHalfHeight
                canvas.drawRect(
                    (centerX - halfWidth).roundToInt().toFloat(),
                    centerY - cutHalfHeight,
                    (centerX + halfWidth).roundToInt().toFloat(),
                    centerY + cutHalfHeight,
                    notchCutPaint
                )
            }
            canvas.restoreToCount(layerSaveCount)
        }

        // 5. Render the active Playhead shape cleanly ON TOP of track, SponsorBlock, and chapter cuts.
        seekbarRenderer.drawPlayhead(
            canvas = canvas,
            headX = thumbX,
            centerY = centerY,
            baseRadiusPx = scrubberRadiusPx,
            density = density,
            shape = seekbarStyle.playheadShape,
            headColor = scrubberColorValue,
            timeSec = animTimeSec,
            playBlend = playBlend,
            scrubBlend = scrubBlend,
        )
    }

    private fun moveToward(current: Float, target: Float, maxDelta: Float): Float = when {
        current < target -> (current + maxDelta).coerceAtMost(target)
        current > target -> (current - maxDelta).coerceAtLeast(target)
        else -> target
    }
}
