package com.deniscerri.ytdl.ui.play

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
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
    private val notchWidthPx = 2.5f * density
    private val notchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(235, 0, 0, 0)
    }

    private val barHeightPx: Float
    private val barGravity: Int
    private val playedColorValue: Int
    private val unplayedColorValue: Int

    private val segmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sponsorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var chapterFractions = FloatArray(0)
    private var sponsorRanges: List<SponsorRange> = emptyList()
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
        unplayedColorValue = styled.getColor(
            androidx.media3.ui.R.styleable.DefaultTimeBar_unplayed_color,
            Color.parseColor("#40FFFFFF")
        )
        styled.recycle()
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
        super.onDraw(canvas)
        if (chapterFractions.isEmpty() && sponsorRanges.isEmpty()) return

        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val usableWidth = (right - left).coerceAtLeast(1f)
        val centerY = if (barGravity == DefaultTimeBar.BAR_GRAVITY_BOTTOM) {
            height - paddingBottom - barHeightPx / 2f
        } else {
            height / 2f
        }
        val baseHalfHeight = barHeightPx / 2f

        // 1. Expand the chapter currently under the scrubbing thumb (YouTube-style scrub focus).
        var activeChapterStart = -1f
        var activeChapterEnd = -1f
        if (expandFraction > 0.01f && scrubFraction >= 0f && chapterFractions.isNotEmpty()) {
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
            val expandedHalf = baseHalfHeight * (1f + 1.35f * expandFraction)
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
            val halfH = if (overlapsExpanded) baseHalfHeight * (1f + 1.35f * expandFraction) else baseHalfHeight
            sponsorPaint.color = range.color
            if (range.isPointMarker) {
                val radius = (halfH + 2.2f * density).coerceAtLeast(3.5f * density)
                canvas.drawCircle(segLeft, centerY, radius, sponsorPaint)
            } else {
                val segRight = (left + usableWidth * range.endFrac).coerceAtLeast(segLeft + 2f * density)
                canvas.drawRect(segLeft, centerY - halfH, segRight, centerY + halfH, sponsorPaint)
            }
        }

        // 3. Draw physical chapter notches last so expanded bars & sponsor segments stay crisply split.
        if (chapterFractions.isNotEmpty()) {
            val notchHalfHeight = (barHeightPx * (1f + 1.5f * expandFraction) + 2f * density) / 2f
            val halfWidth = notchWidthPx / 2f
            chapterFractions.forEach { fraction ->
                val centerX = left + usableWidth * fraction
                canvas.drawRect(
                    (centerX - halfWidth).roundToInt().toFloat(),
                    (centerY - notchHalfHeight).roundToInt().toFloat(),
                    (centerX + halfWidth).roundToInt().toFloat(),
                    (centerY + notchHalfHeight).roundToInt().toFloat(),
                    notchPaint
                )
            }
        }
    }
}
