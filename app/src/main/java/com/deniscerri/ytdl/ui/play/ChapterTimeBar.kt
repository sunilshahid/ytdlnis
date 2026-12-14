package com.deniscerri.ytdl.ui.play

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.util.AttributeSet
import android.view.animation.DecelerateInterpolator
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import com.deniscerri.ytdl.playback.chapters.SponsorBlockCategory
import com.deniscerri.ytdl.playback.chapters.SponsorSegment
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * [DefaultTimeBar] with:
 * - Crisp YouTube-style physical chapter gap notches,
 * - Smooth active-chapter vertical expansion while scrubbing,
 * - Highlighted SponsorBlock segment overlays in ReVanced Extended category colors.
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
    private val playedColorValue: Int
    private val scrubberRadiusPx: Float
    private val scrubberDraggedRadiusPx: Float

    private val segmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sponsorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var chapterFractions = FloatArray(0)
    private var sponsorRanges: List<SponsorRange> = emptyList()
    private var trackedPositionMs = 0L
    private var trackedDurationMs = 0L
    private var scrubActive = false
    private var scrubFraction = -1f
    private var expandFraction = 0f
    private var expandAnimator: ValueAnimator? = null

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

    override fun setPosition(position: Long) {
        trackedPositionMs = position.coerceAtLeast(0L)
        super.setPosition(position)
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
     * Tracks scrub state so the active chapter under the thumb swells cleanly (YouTube behavior).
     */
    fun setScrubState(isScrubbing: Boolean, positionMs: Long, durationMs: Long) {
        val nextFrac = if (isScrubbing && durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            -1f
        }
        val stateChanged = scrubActive != isScrubbing
        val moved = abs(nextFrac - scrubFraction) > 0.001f
        scrubActive = isScrubbing
        scrubFraction = nextFrac

        if (stateChanged) {
            animateExpansion(if (isScrubbing) 1f else 0f)
        } else if (moved) {
            invalidate()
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

    override fun onDetachedFromWindow() {
        expandAnimator?.cancel()
        expandAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val hasChapters = chapterFractions.isNotEmpty()
        val hasSponsors = sponsorRanges.isNotEmpty()
        if (!hasChapters && !hasSponsors) {
            super.onDraw(canvas)
            return
        }

        val layerSaveCount = if (hasChapters) {
            canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        } else {
            -1
        }

        super.onDraw(canvas)

        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val usableWidth = (right - left).coerceAtLeast(1f)
        val centerY = if (barGravity == DefaultTimeBar.BAR_GRAVITY_BOTTOM) {
            height - paddingBottom - barHeightPx / 2f
        } else {
            height / 2f
        }
        val baseHalfHeight = barHeightPx / 2f
        val expandedHalf = baseHalfHeight * (1f + 1.35f * expandFraction)

        // 1. Expand the chapter currently under the scrubbing thumb (YouTube-style scrub focus).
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

        // 2. Highlight SponsorBlock segments & Highlight point markers in exact category colors.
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

        // 3. Carve soft translucent cuts strictly inside the seekbar height (never bleeding black above/below
        //    and leaving the scrubber thumb intact when it crosses a chapter boundary).
        if (hasChapters) {
            val halfWidth = notchWidthPx / 2f
            val activeFrac = when {
                scrubActive && scrubFraction >= 0f -> scrubFraction
                trackedDurationMs > 0L -> (trackedPositionMs.toFloat() / trackedDurationMs.toFloat()).coerceIn(0f, 1f)
                else -> -1f
            }
            val thumbX = if (activeFrac >= 0f) left + usableWidth * activeFrac else Float.NEGATIVE_INFINITY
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
    }
}
