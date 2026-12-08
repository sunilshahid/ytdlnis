package com.deniscerri.ytdl.ui.play.lyrics

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsLine
import com.deniscerri.ytdl.lyrics.LyricsWord
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsLineAnimation
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsWordEffect
import com.deniscerri.ytdl.lyrics.theme.LyricsWordHighlightStyle
import com.google.android.material.color.MaterialColors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

enum class LyricsDisplayMode {
    SYNCED,
    WORD_BY_WORD,
    KARAOKE,
    SIMPLE,
    CINEMA,
    BILINGUAL,
    VINYL_STAGE,
    KINETIC
}

/**
 * Lightweight lyrics renderer.
 *
 * It owns no player state: the activity feeds media position, and the view computes the active
 * line/word from the document. Supports plain text, line-synced scrolling and a karaoke wipe when
 * the source has per-word timings.
 *
 * Scrolling is fully driven here: drags are followed directly, releases fling with [OverScroller],
 * and one second after the user stops the view animates back to the line that is playing.
 */
class KaraokeLyricsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        1f,
        resources.displayMetrics
    )
    private var baseColor = MaterialColors.getColor(
        this,
        com.google.android.material.R.attr.colorOnSurfaceVariant,
        Color.LTGRAY
    )
    private var accentColor = MaterialColors.getColor(
        this,
        com.google.android.material.R.attr.colorPrimary,
        Color.WHITE
    )
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 19f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        color = baseColor
    }
    private val activePaint = Paint(textPaint).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = 26f * density
        color = accentColor
    }
    private val inactivePaint = Paint(textPaint)
    private val translationPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * density
        color = baseColor
    }

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimHeight = 36f * density
    private var topScrimShader: android.graphics.Shader? = null
    private var bottomScrimShader: android.graphics.Shader? = null
    private val wipeFeatherPx = 32f * density
    private val cleanFeatherPx = 6f * density
    private var cachedGradientShader: LinearGradient? = null
    private var cachedGradientKey: String = ""
    private var cachedWipeComposeShader: ComposeShader? = null
    private var cachedComposeKey: String = ""

    private var themeConfig: LyricsThemeConfig = LyricsThemeConfig()
    private var artGradientStops: List<Int>? = null
    private var customActiveTypeface: Typeface? = null
    private var customInactiveTypeface: Typeface? = null
    private var activeLineEnteredAtMs: Long = 0L

    private var document: LyricsDocument? = null
    private var anchorPositionMs = 0L
    private var anchorElapsedMs = 0L
    private var mode = LyricsDisplayMode.SYNCED
    private var approximateWordTimings = false
    private var showRomanization = false
    private var isPlaying = false
    private var playbackSpeed = 1f

    fun applyThemeConfig(
        config: LyricsThemeConfig,
        activeTypeface: Typeface?,
        inactiveTypeface: Typeface?,
        artColors: List<Int>?
    ) {
        val layoutDirty =
            themeConfig.alignment != config.alignment ||
                themeConfig.fontId != config.fontId ||
                themeConfig.activeFontWeight != config.activeFontWeight ||
                themeConfig.inactiveFontWeight != config.inactiveFontWeight ||
                themeConfig.activeSizeSp != config.activeSizeSp ||
                themeConfig.inactiveSizeSp != config.inactiveSizeSp ||
                themeConfig.lineHeightFactor != config.lineHeightFactor ||
                themeConfig.letterSpacingSp != config.letterSpacingSp ||
                customActiveTypeface != activeTypeface ||
                customInactiveTypeface != inactiveTypeface

        themeConfig = config
        artGradientStops = artColors
        customActiveTypeface = activeTypeface
        customInactiveTypeface = inactiveTypeface

        val activeTf = activeTypeface ?: LyricsFontManager.resolveWeightedTypeface(
            context,
            config.fontId,
            config.activeFontWeight
        )
        val inactiveTf = inactiveTypeface ?: LyricsFontManager.resolveWeightedTypeface(
            context,
            config.fontId,
            config.inactiveFontWeight
        )

        activePaint.typeface = activeTf
        textPaint.typeface = inactiveTf
        inactivePaint.typeface = inactiveTf
        translationPaint.typeface = inactiveTf

        activePaint.textSize = config.activeSizeSp * density * textScale
        val inactivePx = config.inactiveSizeSp * density * textScale
        textPaint.textSize = inactivePx
        inactivePaint.textSize = inactivePx
        translationPaint.textSize = (config.inactiveSizeSp * 0.72f).coerceAtLeast(11f) * density * textScale

        val activeEm = config.letterSpacingSp / config.activeSizeSp.coerceAtLeast(12f)
        val inactiveEm = config.letterSpacingSp / config.inactiveSizeSp.coerceAtLeast(12f)
        activePaint.letterSpacing = activeEm
        textPaint.letterSpacing = inactiveEm
        inactivePaint.letterSpacing = inactiveEm

        if (!config.useAlbumArtColors) {
            baseColor = config.inactiveColorArgb
            accentColor = if (config.useActiveGradient) {
                config.resolvedGradientColors().firstOrNull() ?: config.activeColorArgb
            } else {
                config.activeColorArgb
            }
            textPaint.color = baseColor
            activePaint.color = accentColor
            translationPaint.color = baseColor
        } else if (!artColors.isNullOrEmpty()) {
            accentColor = artColors.first()
            baseColor = config.inactiveColorArgb
            textPaint.color = baseColor
            activePaint.color = accentColor
            translationPaint.color = baseColor
        }

        cachedGradientKey = ""
        cachedComposeKey = ""
        if (layoutDirty) {
            rebuildLayout()
            scrollY = targetScrollForActive() ?: scrollY.coerceIn(0f, maxScroll)
        }
        invalidate()
    }

    fun setApproximateWordTimings(enabled: Boolean) {
        if (approximateWordTimings == enabled) return
        approximateWordTimings = enabled
        rebuildLayout()
        invalidate()
    }

    fun isApproximateWordTimings(): Boolean = approximateWordTimings

    fun setShowRomanization(show: Boolean) {
        if (showRomanization == show) return
        showRomanization = show
        rebuildLayout()
        invalidate()
    }

    fun isShowRomanization(): Boolean = showRomanization

    fun setTextScale(scale: Float) {
        val clamped = scale.coerceIn(0.8f, 1.4f)
        if (abs(clamped - textScale) < 0.005f) return
        textScale = clamped
        activePaint.textSize = themeConfig.activeSizeSp * density * clamped
        val inactivePx = themeConfig.inactiveSizeSp * density * clamped
        textPaint.textSize = inactivePx
        inactivePaint.textSize = inactivePx
        translationPaint.textSize = (themeConfig.inactiveSizeSp * 0.72f).coerceAtLeast(11f) * density * clamped
        rebuildLayout()
        invalidate()
    }

    var onUserInteractionListener: (() -> Unit)? = null
    var onScrollDirectionListener: ((isScrollingUpToHeader: Boolean) -> Unit)? = null

    fun setPlaybackState(playing: Boolean, speed: Float = 1f) {
        val cleanSpeed = speed.coerceAtLeast(0.1f)
        val speedChanged = playbackSpeed != cleanSpeed
        val playingChanged = isPlaying != playing
        if (!playingChanged && !speedChanged) return
        val currentSmooth = effectivePositionMs()
        anchorPositionMs = currentSmooth
        anchorElapsedMs = if (playing) SystemClock.elapsedRealtime() else 0L
        isPlaying = playing
        playbackSpeed = cleanSpeed
        if (playing &&
            (mode == LyricsDisplayMode.WORD_BY_WORD || mode == LyricsDisplayMode.KARAOKE) &&
            document?.isSynced == true
        ) {
            postInvalidateOnAnimation()
        } else {
            invalidate()
        }
    }

    private fun effectivePositionMs(): Long {
        if (!isPlaying || anchorElapsedMs == 0L) {
            return anchorPositionMs
        }
        val elapsedDelta = (SystemClock.elapsedRealtime() - anchorElapsedMs).coerceAtLeast(0L)
        return anchorPositionMs + (elapsedDelta * playbackSpeed).toLong()
    }

    var onLineClickListener: ((LyricsLine) -> Unit)? = null
    var onLyricsClickListener: (() -> Unit)? = null

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
    private val maxFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()

    private var lineLayouts: List<LineLayout> = emptyList()
    private var contentHeight = 0f
    private var scrollY = 0f
    private var maxScroll = 0f
    private var lastActiveLine = -1
    private var lastTouchY = 0f
    private var directionAnchorY = 0f
    private var lastMoveDir = 0
    private var isDragging = false

    /** Where the active line should sit inside the view (0.5 = vertically centered). */
    private var focusFraction = 0.5f

    private var velocityTracker: VelocityTracker? = null
    private val flingScroller = OverScroller(context)
    private var flingRunnable: Runnable? = null
    private var isFlinging = false

    /** Wall clock until which playback must not move the list because the user is browsing. */
    private var userScrollUntil = 0L
    private var snapRunnable: Runnable? = null
    private var scrollAnimator: ValueAnimator? = null

    init {
        // Hardware rendering throughout: no BlurMaskFilter is used anymore, so the per-frame
        // karaoke redraws run on the GPU pipeline instead of a full-view software bitmap.
    }

    private var textScale = 1.0f
    private val horizontalPadding = 20f * density
    private val verticalPadding = 14f * density
    private val lineSpacing: Float get() = 18f * density * textScale * (themeConfig.lineHeightFactor / 1.30f)
    private val rowHeight: Float get() = max(activePaint.textSize * 1.28f, 34f * density * textScale * (themeConfig.lineHeightFactor / 1.30f))
    private val wordSpace: Float get() = activePaint.measureText(" ")
    private val inactiveWordSpace: Float get() = textPaint.measureText(" ")
    private val romHeight: Float get() = 22f * density * textScale

    fun setDocument(document: LyricsDocument?) {
        this.document = document
        lastActiveLine = -1
        anchorElapsedMs = if (isPlaying) SystemClock.elapsedRealtime() else 0L
        activeLineEnteredAtMs = SystemClock.elapsedRealtime()
        cancelScrollAnimation()
        cancelFling()
        cancelSnap()
        userScrollUntil = 0L
        scrollY = 0f
        rebuildLayout()
        scrollY = targetScrollForActive() ?: 0f
        contentDescription = document?.activeLine(effectivePositionMs())?.text
        invalidate()
    }

    /**
     * Swaps in a document whose text is identical but whose offset changed. Skips the layout
     * rebuild (glyph layout, wrap and romanization are unchanged) and keeps the current scroll
     * position, so tapping the offset buttons doesn't reset the view.
     */
    fun updateOffset(document: LyricsDocument?) {
        val next = document ?: return
        if (lineLayouts.isEmpty()) {
            setDocument(next)
            return
        }
        this.document = next
        val pos = effectivePositionMs()
        contentDescription = next.activeLine(pos)?.text
        val active = next.activeLineIndex(pos)
        if (active != lastActiveLine) {
            lastActiveLine = active
            activeLineEnteredAtMs = SystemClock.elapsedRealtime()
            if (next.isSynced && !isUserScrolling()) {
                animateToActive(FOLLOW_ANIMATION_MS)
            }
        }
        invalidate()
    }

    fun setMode(mode: LyricsDisplayMode) {
        if (this.mode == mode) return
        this.mode = mode
        cancelScrollAnimation()
        cancelFling()
        cancelSnap()
        userScrollUntil = 0L
        scrollY = 0f
        lastActiveLine = -1
        rebuildLayout()
        scrollY = targetScrollForActive() ?: 0f
        invalidate()
    }

    fun getMode(): LyricsDisplayMode = mode

    /**
     * Recolors the lyrics. `base` is inactive text, `active` the highlighted line. Passing null
     * keeps the current color (theme default on first call).
     */
    fun setColors(base: Int?, active: Int?) {
        val newBase = base ?: MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            Color.LTGRAY
        )
        val newAccent = active ?: MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorPrimary,
            Color.WHITE
        )
        if (baseColor == newBase && accentColor == newAccent) return
        baseColor = newBase
        accentColor = newAccent
        textPaint.color = baseColor
        activePaint.color = accentColor
        translationPaint.color = baseColor
        cachedComposeKey = ""
        invalidate()
    }

    /**
     * Used by the sheet: in the half-expanded state the bottom part of the view is off-screen,
     * so the active line is placed in the middle of the visible area instead of the full height.
     */
    fun setFocusFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0.15f, 0.85f)
        if (abs(clamped - focusFraction) < 0.005f) return
        focusFraction = clamped
        if (document?.isSynced == true && !isUserScrolling()) {
            animateToActive(FOCUS_ANIMATION_MS)
        } else {
            invalidate()
        }
    }

    fun setPosition(ms: Long) {
        val now = SystemClock.elapsedRealtime()
        val smooth = effectivePositionMs()
        val drift = ms - smooth
        // Re-anchor strictly when paused, initializing, or when genuine drift / seek exceeds 80 ms.
        // Inside <= 80 ms the continuous frame clock extrapolates uninterrupted at 60 FPS.
        if (!isPlaying || anchorElapsedMs == 0L || abs(drift) > 80L) {
            anchorPositionMs = ms
            anchorElapsedMs = if (isPlaying) now else 0L
        }
        val effectivePos = effectivePositionMs()
        val active = document?.activeLineIndex(effectivePos) ?: -1
        contentDescription = document?.lines?.getOrNull(active)?.text
        if (active != lastActiveLine) {
            lastActiveLine = active
            activeLineEnteredAtMs = now
            if (document?.isSynced == true && !isUserScrolling()) {
                animateToActive(FOLLOW_ANIMATION_MS)
            }
        }
        postInvalidateOnAnimation()
    }

    private fun isUserScrolling(): Boolean =
        isDragging || isFlinging || SystemClock.uptimeMillis() < userScrollUntil

    private fun animateToActive(durationMs: Long) {
        val target = targetScrollForActive() ?: return
        animateScrollTo(target, durationMs)
    }

    /**
     * Drops the browse hold and animates straight back to the line that is playing now.
     * Tapping the lyrics is an explicit request to stop browsing, so it must not wait out
     * [SNAP_DELAY_MS] the way a scroll release does.
     */
    fun returnToActiveLine() {
        if (document?.isSynced != true || mode == LyricsDisplayMode.SIMPLE) {
            invalidate()
            return
        }
        userScrollUntil = 0L
        isDragging = false
        cancelSnap()
        cancelFling()
        animateToActive(SNAP_ANIMATION_MS)
    }

    /** Puts [layout] at the focus position right away (used when a tap seeks to that line). */
    private fun anchorTo(layout: LineLayout) {
        if (document?.isSynced != true || mode == LyricsDisplayMode.SIMPLE) return
        userScrollUntil = 0L
        isDragging = false
        cancelSnap()
        cancelFling()
        animateScrollTo(
            layout.top + layout.height / 2f - height * focusFraction,
            SNAP_ANIMATION_MS
        )
    }

    private fun animateScrollTo(target: Float, durationMs: Long) {
        val clamped = target.coerceIn(0f, maxScroll)
        if (abs(clamped - scrollY) < 0.5f) {
            scrollY = clamped
            invalidate()
            return
        }
        cancelScrollAnimation()
        scrollAnimator = ValueAnimator.ofFloat(scrollY, clamped).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                scrollY = animation.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun cancelScrollAnimation() {
        scrollAnimator?.cancel()
        scrollAnimator = null
    }

    private fun targetScrollForActive(): Float? {
        if (mode == LyricsDisplayMode.SIMPLE) return null
        val doc = document ?: return null
        if (!doc.isSynced) return null
        val active = doc.activeLineIndex(effectivePositionMs())
        if (active < 0) return 0f
        val layout = lineLayouts.getOrNull(active) ?: return 0f
        return (layout.top + layout.height / 2f - height * focusFraction)
            .coerceIn(0f, maxScroll)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
        updateScrims(w, h)
        if (oldh == 0 && document?.isSynced == true) {
            scrollY = targetScrollForActive() ?: 0f
        } else {
            scrollY = scrollY.coerceIn(0f, maxScroll)
        }
    }

    private fun updateScrims(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val surface = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurface,
            Color.BLACK
        )
        topScrimShader = android.graphics.LinearGradient(
            0f, 0f, 0f, scrimHeight,
            surface, Color.TRANSPARENT,
            android.graphics.Shader.TileMode.CLAMP
        )
        bottomScrimShader = android.graphics.LinearGradient(
            0f, h - scrimHeight, 0f, h.toFloat(),
            Color.TRANSPARENT, surface,
            android.graphics.Shader.TileMode.CLAMP
        )
    }

    private fun countGraphemes(text: String): Int {
        val it = java.text.BreakIterator.getCharacterInstance()
        it.setText(text)
        var count = 0
        while (it.next() != java.text.BreakIterator.DONE) {
            count++
        }
        return count.coerceAtLeast(1)
    }

    private fun rebuildLayout() {
        val doc = document ?: run {
            lineLayouts = emptyList()
            contentHeight = 0f
            maxScroll = 0f
            return
        }
        if (width == 0) return
        val availableWidth = max(1f, width - horizontalPadding * 2)
        val layouts = mutableListOf<LineLayout>()
        var y = verticalPadding

        doc.lines.forEachIndexed { index, line ->
            val resolvedWords = when {
                line.hasWordTimings -> line.words
                approximateWordTimings -> doc.approximateWordsForLine(index)
                else -> emptyList()
            }
            val timed = resolvedWords.isNotEmpty()
            val words = if (timed) {
                resolvedWords.map { it.text }
            } else {
                line.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            }
            if (words.isEmpty()) return@forEachIndexed

            val isRtl = isRtlText(line.text)

            // Two wrap passes: the active line is laid out with the large bold metrics so it
            // never clips, while inactive lines wrap with their own (smaller) metrics so they
            // fill the row completely before moving to the next one.
            val activeRows = buildRows(words, resolvedWords, activePaint, wordSpace, availableWidth, isRtl)
            val inactiveRows = buildRows(words, emptyList(), textPaint, inactiveWordSpace, availableWidth, isRtl)
            val rowCount = max(activeRows.size, inactiveRows.size)

            val romText = line.romanization?.takeIf { showRomanization && it.isNotBlank() }
            val wrappedRomLines = if (romText != null) {
                wrapText(romText, translationPaint, availableWidth)
            } else {
                emptyList()
            }
            val romLineHeight = translationPaint.textSize * 1.35f
            val romGap = 4f * density * textScale
            val romExtra = if (wrappedRomLines.isNotEmpty()) {
                romGap + wrappedRomLines.size * romLineHeight
            } else {
                0f
            }
            // The rom block is positioned from romTop inside drawLine; the height budget here
            // must cover it fully or it bleeds into the next line (text overlap bug).
            val lineHeight = rowCount * rowHeight + lineSpacing + romExtra
            val romTop = rowCount * rowHeight + romGap
            layouts.add(
                LineLayout(
                    index, line, activeRows, inactiveRows, y, lineHeight,
                    romText,
                    wrappedRomLines,
                    romTop,
                    activeRows.sumOf { it.graphemes },
                    isRtl
                )
            )
            y += lineHeight
        }

        lineLayouts = layouts
        contentHeight = y + verticalPadding
        maxScroll = max(0f, contentHeight - height)
        scrollY = scrollY.coerceIn(0f, maxScroll)
    }

    private fun isRtlText(text: String): Boolean {
        for (i in 0 until text.length) {
            val c = text[i]
            val dir = Character.getDirectionality(c)
            if (dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
                dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC ||
                c in '\u0600'..'\u08FF' || c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF'
            ) {
                return true
            }
            if (dir == Character.DIRECTIONALITY_LEFT_TO_RIGHT) {
                return false
            }
        }
        return false
    }

    /** Greedy word-wrap of [words] into rows that fit [availableWidth] using [paint]'s metrics. */
    private fun buildRows(
        words: List<String>,
        timings: List<LyricsWord>,
        paint: Paint,
        spaceWidth: Float,
        availableWidth: Float,
        isRtl: Boolean = false
    ): List<Row> {
        val rows = mutableListOf<Row>()
        var rowBoxes = mutableListOf<Box>()
        var currentLineWidth = 0f

        fun flushRow() {
            if (rowBoxes.isEmpty()) return
            val usedWidth = currentLineWidth.coerceAtMost(availableWidth)
            val positionedBoxes = if (isRtl) {
                val startRight = when (themeConfig.alignment) {
                    LyricsAlignment.LEFT -> usedWidth
                    LyricsAlignment.CENTER -> (availableWidth + usedWidth) * 0.5f
                    LyricsAlignment.RIGHT -> availableWidth
                }
                var rightX = startRight
                rowBoxes.map { b ->
                    val boxX = rightX - b.width
                    rightX = boxX - spaceWidth
                    b.copy(x = boxX)
                }
            } else {
                val offsetX = when (themeConfig.alignment) {
                    LyricsAlignment.LEFT -> 0f
                    LyricsAlignment.CENTER -> max(0f, (availableWidth - usedWidth) * 0.5f)
                    LyricsAlignment.RIGHT -> max(0f, availableWidth - usedWidth)
                }
                if (offsetX == 0f) rowBoxes.toList() else rowBoxes.map { b -> b.copy(x = b.x + offsetX) }
            }
            rows.add(Row(positionedBoxes, positionedBoxes.sumOf { it.graphemes }))
            rowBoxes = mutableListOf()
            currentLineWidth = 0f
        }

        words.forEachIndexed { wordIndex, word ->
            var measured = paint.measureText(word)
            if (measured > availableWidth) {
                measured = availableWidth
            }
            val neededWidth = if (rowBoxes.isEmpty()) measured else currentLineWidth + spaceWidth + measured
            if (rowBoxes.isNotEmpty() && neededWidth > availableWidth) {
                flushRow()
            }
            val timingWord = timings.getOrNull(wordIndex)
            val boxX = if (isRtl) 0f else (if (rowBoxes.isEmpty()) 0f else currentLineWidth + spaceWidth)
            rowBoxes.add(
                Box(
                    text = word,
                    wordIndex = if (timings.isNotEmpty()) wordIndex else -1,
                    x = boxX,
                    width = measured,
                    startMs = timingWord?.startMs,
                    endMs = timingWord?.endMs,
                    graphemes = countGraphemes(word)
                )
            )
            currentLineWidth = if (rowBoxes.size == 1) measured else currentLineWidth + spaceWidth + measured
        }
        flushRow()
        return rows
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun resolveActiveGradientStops(): List<Int>? {
        if (!themeConfig.useActiveGradient && !themeConfig.useAlbumArtColors) return null
        val stops = themeConfig.resolvedGradientColors(artGradientStops)
        return if (stops.size >= 2) stops else null
    }

    private fun ensureActiveGradientShader(stops: List<Int>): LinearGradient? {
        if (width <= 0 || stops.size < 2) return null
        val key = "${width}_${themeConfig.resolvedAngleDeg()}_${stops.joinToString(",")}"
        if (key == cachedGradientKey && cachedGradientShader != null) return cachedGradientShader
        cachedGradientKey = key
        val angleRad = Math.toRadians(themeConfig.resolvedAngleDeg().toDouble())
        val dx = (cos(angleRad) * width).toFloat()
        val dy = (sin(angleRad) * width * 0.2f).toFloat()
        val startX = if (dx >= 0f) 0f else width.toFloat()
        val endX = if (dx >= 0f) width.toFloat() else 0f
        cachedGradientShader = LinearGradient(
            startX, 0f, endX, dy,
            stops.toIntArray(),
            null,
            Shader.TileMode.CLAMP
        )
        return cachedGradientShader
    }

    private fun sampleGradientColor(stops: List<Int>, fraction: Float): Int {
        if (stops.isEmpty()) return accentColor
        if (stops.size == 1) return stops[0]
        val clamped = fraction.coerceIn(0f, 1f)
        val scaled = clamped * (stops.size - 1)
        val idx = scaled.toInt().coerceIn(0, stops.size - 2)
        val localT = scaled - idx
        return lerpArgb(stops[idx], stops[idx + 1], localT)
    }

    private fun lerpArgb(c1: Int, c2: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * f).roundToInt()
        val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f).roundToInt()
        val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f).roundToInt()
        val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f).roundToInt()
        return Color.argb(a, r, g, b)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val doc = document ?: return
        if (lineLayouts.isEmpty()) return

        val pos = effectivePositionMs()
        val active = if (!doc.isSynced) -1 else doc.activeLineIndex(pos)
        if (active != lastActiveLine && doc.isSynced) {
            lastActiveLine = active
            activeLineEnteredAtMs = SystemClock.elapsedRealtime()
            if (!isUserScrolling()) {
                animateToActive(FOLLOW_ANIMATION_MS)
            }
        }
        val lineTransitionDur = themeConfig.lineTransitionMs.coerceAtLeast(100).toFloat()
        val rawEnterT = if (themeConfig.lineAnimation == LyricsLineAnimation.NONE || activeLineEnteredAtMs == 0L) {
            1f
        } else {
            ((SystemClock.elapsedRealtime() - activeLineEnteredAtMs) / lineTransitionDur).coerceIn(0f, 1f)
        }
        val enterEased = 1f - (1f - rawEnterT) * (1f - rawEnterT) * (1f - rawEnterT)

        canvas.save()
        if (mode == LyricsDisplayMode.SIMPLE) {
            val layout = lineLayouts.getOrNull(active) ?: lineLayouts.first()
            val top = height * focusFraction - layout.height / 2f
            drawLine(canvas, layout, true, doc, top, alpha = 1f, enterProgress = enterEased)
        } else {
            canvas.translate(0f, -scrollY)
            val visibleTop = scrollY - rowHeight * 2
            val visibleBottom = scrollY + height + rowHeight * 2
            lineLayouts.forEach { layout ->
                if (layout.top + layout.height < visibleTop || layout.top > visibleBottom) {
                    return@forEach
                }
                val alpha = when {
                    layout.index == active -> 1f
                    !doc.isSynced -> 1f
                    abs(layout.index - active) <= 2 -> 0.57f
                    else -> 0.28f
                }
                val isLineActive = layout.index == active
                drawLine(
                    canvas = canvas,
                    layout = layout,
                    isActive = isLineActive,
                    doc = doc,
                    top = layout.top,
                    alpha = alpha,
                    enterProgress = if (isLineActive) enterEased else 1f
                )
            }
        }
        canvas.restore()

        val activeLine = doc.lines.getOrNull(active)
        val translation = activeLine?.translation
        if (!showRomanization && !translation.isNullOrBlank()) {
            canvas.drawText(translation, horizontalPadding, height - verticalPadding, translationPaint)
        }

        // Draw top & bottom edge dissolve scrims
        if (width > 0 && height > 0) {
            topScrimShader?.let { shader ->
                scrimPaint.shader = shader
                canvas.drawRect(0f, 0f, width.toFloat(), scrimHeight, scrimPaint)
            }
            bottomScrimShader?.let { shader ->
                scrimPaint.shader = shader
                canvas.drawRect(0f, height.toFloat() - scrimHeight, width.toFloat(), height.toFloat(), scrimPaint)
            }
            scrimPaint.shader = null
        }

        val stillEntering = rawEnterT < 1f
        val shouldStreamFrames = stillEntering || (
            isPlaying &&
                !isDragging &&
                !isFlinging &&
                (mode == LyricsDisplayMode.WORD_BY_WORD || mode == LyricsDisplayMode.KARAOKE) &&
                doc.isSynced
            )
        if (shouldStreamFrames) {
            postInvalidateOnAnimation()
        }
    }

    /**
     * Paints the karaoke sweep for one word as a single uninterrupted gradient: full theme colour
     * behind the edge, a soft feathered ramp at the edge, transparent ahead of it.
     *
     * The shadow layer is applied by the caller and is intentionally **not** clipped here — the
     * halo has to be able to bloom past the glyph and lead the sweep edge, which is what reads as
     * a moving glow. Two-pass clipping (solid band + separate feather band) is deliberately gone:
     * it produced a colour seam at the edge and destroyed the shadow.
     */
    private fun drawFeatheredSweep(
        canvas: Canvas,
        text: String,
        boxLeft: Float,
        baselineY: Float,
        boxWidth: Float,
        progress: Float,
        isRtl: Boolean,
        gradientStops: List<Int>?,
        solidFallbackColor: Int,
        alpha: Float,
        paint: Paint,
        glowSweep: Boolean
    ) {
        if (boxWidth <= 0f || progress <= 0f) return
        val clamped = progress.coerceIn(0f, 1f)
        val feather = (if (glowSweep) wipeFeatherPx else cleanFeatherPx)
            .coerceAtMost(boxWidth * 0.65f)
            .coerceAtLeast(1f)
        val viewW = max(1f, width.toFloat())

        val edge = if (isRtl) boxLeft + boxWidth * (1f - clamped) else boxLeft + boxWidth * clamped
        val x0 = if (isRtl) boxLeft + boxWidth else boxLeft
        val x1 = if (isRtl) edge - feather else edge + feather
        val span = x1 - x0
        if (abs(span) < 1f) return

        val startFrac = (x0 / viewW).coerceIn(0f, 1f)
        val edgeFrac = (edge / viewW).coerceIn(0f, 1f)
        val startColor = if (gradientStops != null) {
            applyAlpha(sampleGradientColor(gradientStops, startFrac), alpha)
        } else {
            solidFallbackColor
        }
        val edgeColor = if (gradientStops != null) {
            applyAlpha(sampleGradientColor(gradientStops, edgeFrac), alpha)
        } else {
            solidFallbackColor
        }
        val mid = ((edge - x0) / span).coerceIn(0.02f, 0.98f)

        paint.shader = LinearGradient(
            x0, baselineY, x1, baselineY,
            intArrayOf(startColor, edgeColor, Color.TRANSPARENT),
            floatArrayOf(0f, mid, 1f),
            Shader.TileMode.CLAMP
        )
        paint.alpha = 255
        canvas.drawText(text, boxLeft, baselineY, paint)
        paint.shader = null
    }

    private fun applyLineEntranceTransform(
        canvas: Canvas,
        layout: LineLayout,
        top: Float,
        enterProgress: Float,
        lineAlpha: Float
    ): Float {
        if (enterProgress >= 1f || themeConfig.lineAnimation == LyricsLineAnimation.NONE) return lineAlpha
        val inv = 1f - enterProgress
        val anchorX = when (themeConfig.alignment) {
            LyricsAlignment.LEFT -> horizontalPadding
            LyricsAlignment.CENTER -> width * 0.5f
            LyricsAlignment.RIGHT -> width - horizontalPadding
        }
        val anchorY = top + layout.height * 0.5f
        return when (themeConfig.lineAnimation) {
            LyricsLineAnimation.NONE -> lineAlpha
            LyricsLineAnimation.FADE -> lineAlpha * (0.35f + 0.65f * enterProgress)
            LyricsLineAnimation.SLIDE_UP -> {
                canvas.translate(0f, inv * 14f * density)
                lineAlpha * (0.45f + 0.55f * enterProgress)
            }
            LyricsLineAnimation.DROP -> {
                canvas.translate(0f, -inv * 14f * density)
                lineAlpha * (0.45f + 0.55f * enterProgress)
            }
            LyricsLineAnimation.SCALE -> {
                val s = 0.90f + 0.10f * enterProgress
                canvas.scale(s, s, anchorX, anchorY)
                lineAlpha * (0.5f + 0.5f * enterProgress)
            }
            LyricsLineAnimation.ZOOM_IN -> {
                val s = 0.80f + 0.20f * enterProgress
                canvas.scale(s, s, anchorX, anchorY)
                lineAlpha * (0.35f + 0.65f * enterProgress)
            }
            LyricsLineAnimation.WIPE -> {
                canvas.clipRect(0f, top - rowHeight, width * enterProgress, top + layout.height + rowHeight)
                lineAlpha
            }
            LyricsLineAnimation.EXPAND_FROM_CENTER -> {
                val half = width * 0.5f * enterProgress
                canvas.clipRect(width * 0.5f - half, top - rowHeight, width * 0.5f + half, top + layout.height + rowHeight)
                lineAlpha * (0.4f + 0.6f * enterProgress)
            }
            LyricsLineAnimation.CASCADE -> {
                canvas.translate(0f, inv * 10f * density)
                lineAlpha * (0.4f + 0.6f * enterProgress)
            }
            LyricsLineAnimation.FOCUS_PULL -> {
                val s = 0.94f + 0.06f * enterProgress
                canvas.scale(s, s, anchorX, anchorY)
                lineAlpha * (0.25f + 0.75f * enterProgress * enterProgress)
            }
            LyricsLineAnimation.SPLIT_FLAP_3D -> {
                canvas.translate(0f, inv * 12f * density)
                val sy = 0.65f + 0.35f * enterProgress
                canvas.scale(1f, sy, anchorX, top + layout.height)
                lineAlpha * (0.3f + 0.7f * enterProgress)
            }
            LyricsLineAnimation.ELASTIC_TRACKING -> {
                canvas.translate(0f, inv * 12f * density)
                val sx = 1f + inv * 0.08f
                canvas.scale(sx, 1f, anchorX, anchorY)
                lineAlpha * (0.35f + 0.65f * enterProgress)
            }
            LyricsLineAnimation.GLOW_BLOOM -> {
                val s = 0.96f + 0.04f * enterProgress
                canvas.scale(s, s, anchorX, anchorY)
                lineAlpha * (0.3f + 0.7f * enterProgress)
            }
            LyricsLineAnimation.SLIDE_SWIPE -> {
                val dir = if (themeConfig.alignment == LyricsAlignment.RIGHT) 1f else -1f
                canvas.translate(dir * inv * 24f * density, 0f)
                lineAlpha * (0.3f + 0.7f * enterProgress)
            }
        }
    }

    private fun drawLine(
        canvas: Canvas,
        layout: LineLayout,
        isActive: Boolean,
        doc: LyricsDocument,
        top: Float,
        alpha: Float = 1f,
        enterProgress: Float = 1f
    ) {
        var y = top + rowHeight * 0.78f
        val pos = effectivePositionMs()
        val activeGradientStops = resolveActiveGradientStops()
        val effectiveAlpha = if (isActive) {
            canvas.save()
            applyLineEntranceTransform(canvas, layout, top, enterProgress, alpha)
        } else {
            alpha
        }

        if (isActive) {
            val effect = themeConfig.wordEffect
            val nowMs = SystemClock.uptimeMillis()
            val glowColor = activeGradientStops?.firstOrNull() ?: accentColor

            layout.rows.forEachIndexed { rowIndex, row ->
                var rowOffsetY = 0f
                var rowAlpha = effectiveAlpha
                if (themeConfig.lineAnimation == LyricsLineAnimation.CASCADE && enterProgress < 1f) {
                    val staggered = ((enterProgress * 1.35f) - rowIndex * 0.18f).coerceIn(0f, 1f)
                    rowOffsetY = (1f - staggered) * 8f * density
                    rowAlpha *= (0.3f + 0.7f * staggered)
                }

                row.boxes.forEach { box ->
                    val paint = activePaint
                    val boxLeft = horizontalPadding + box.x
                    val wordStart = box.startMs
                    val wordEnd = box.endMs

                    // Compute smooth 0..1 progress per word cleanly across exact, approximated, or line-synced lyrics
                    val wordProgress: Float? = when {
                        effect == LyricsWordEffect.NONE && mode != LyricsDisplayMode.KARAOKE && mode != LyricsDisplayMode.WORD_BY_WORD -> null
                        box.wordIndex >= 0 && wordStart != null && wordEnd != null -> {
                            // Always use the real word window. Stretching it to perWordRevealMs
                            // made the sweep keep crawling into the next word after the syllable
                            // had already been sung, which read as laggy, smeared motion.
                            doc.effectiveWordProgress(wordStart, wordEnd, pos)
                        }
                        mode == LyricsDisplayMode.KARAOKE || mode == LyricsDisplayMode.WORD_BY_WORD -> {
                            val lineProgress = doc.lineProgress(pos)
                            val rowTotalGraphemes = layout.totalGraphemes.coerceAtLeast(1)
                            val boxesBefore = layout.rows.takeWhile { it !== row }.sumOf { it.graphemes } +
                                row.boxes.takeWhile { it !== box }.sumOf { it.graphemes }
                            val boxStartFrac = boxesBefore.toFloat() / rowTotalGraphemes
                            val boxEndFrac = (boxesBefore + box.graphemes).toFloat() / rowTotalGraphemes
                            ((lineProgress - boxStartFrac) / (boxEndFrac - boxStartFrac).coerceAtLeast(0.001f))
                                .coerceIn(0f, 1f)
                        }
                        else -> null
                    }

                    val activeWordColor = if (activeGradientStops != null) {
                        val centerFrac = ((boxLeft + box.width * 0.5f) / max(1f, width.toFloat())).coerceIn(0f, 1f)
                        applyAlpha(sampleGradientColor(activeGradientStops, centerFrac), rowAlpha)
                    } else {
                        applyAlpha(accentColor, rowAlpha)
                    }
                    val fullGradientShader = activeGradientStops?.let { ensureActiveGradientShader(it) }

                    val hasWordAnim = wordProgress != null &&
                        (mode == LyricsDisplayMode.KARAOKE || mode == LyricsDisplayMode.WORD_BY_WORD) &&
                        effect != LyricsWordEffect.NONE

                    if (hasWordAnim) {
                        val isSinging = wordProgress > 0f && wordProgress < 1f
                        val isFullySung = wordProgress >= 1f
                        val sinWave = if (isSinging) sin(wordProgress * Math.PI).toFloat() else 0f
                        val isKaraokeSweepStyle = themeConfig.wordHighlightStyle == LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP
                        // Crisp neutral unlit grey on Mode B / high readability on Mode A
                        val unlitBaseAlpha = if (isKaraokeSweepStyle) 0.72f else 0.88f

                        var dy = rowOffsetY
                        var wordScale = 1f
                        when (effect) {
                            LyricsWordEffect.BOUNCE -> if (isSinging) {
                                dy += -5.2f * density * sinWave.pow(0.75f)
                                wordScale = 1f + 0.06f * sinWave
                            }
                            LyricsWordEffect.PULSE -> if (isSinging) {
                                wordScale = 1f + 0.11f * sinWave
                            }
                            LyricsWordEffect.WAVE -> if (isPlaying) {
                                val phase = (nowMs % 1400L) / 1400.0 * Math.PI * 2.0 - box.wordIndex * 0.72
                                val ripple = if (isSinging) 1f else if (isFullySung) 0.52f else 0.16f
                                dy += (-4.8f * density * sin(phase).toFloat()) * ripple
                                wordScale = 1f + 0.028f * ((sin(phase).toFloat() + 1f) * 0.5f) * ripple
                            }
                            LyricsWordEffect.LETTER_BY_LETTER -> if (isSinging) {
                                dy += -2.8f * density * sinWave
                                wordScale = 1f + 0.045f * sinWave
                            }
                            else -> if (isSinging && isKaraokeSweepStyle) {
                                dy += -1.2f * density * sinWave
                            }
                        }

                        canvas.save()
                        if (dy != 0f) canvas.translate(0f, dy)
                        if (wordScale != 1f) {
                            canvas.scale(wordScale, wordScale, boxLeft + box.width * 0.5f, y - rowHeight * 0.25f)
                        }

                        when (effect) {
                            LyricsWordEffect.COLOR_FADE -> {
                                val dimBase = applyAlpha(baseColor, rowAlpha * unlitBaseAlpha)
                                paint.color = lerpArgb(dimBase, activeWordColor, wordProgress)
                                if (wordProgress >= 0.98f && fullGradientShader != null) {
                                    paint.shader = fullGradientShader
                                    paint.alpha = (255 * rowAlpha.coerceIn(0f, 1f)).roundToInt()
                                } else {
                                    paint.shader = null
                                }
                                canvas.drawText(box.text, boxLeft, y, paint)
                                paint.shader = null
                                paint.alpha = 255
                            }
                            LyricsWordEffect.INSTANT_SWAP -> {
                                val lit = wordProgress >= 0.06f
                                if (lit && fullGradientShader != null) {
                                    paint.shader = fullGradientShader
                                    paint.alpha = (255 * rowAlpha.coerceIn(0f, 1f)).roundToInt()
                                } else {
                                    paint.shader = null
                                    paint.color = if (lit) activeWordColor else applyAlpha(baseColor, rowAlpha * unlitBaseAlpha)
                                }
                                canvas.drawText(box.text, boxLeft, y, paint)
                                paint.shader = null
                                paint.alpha = 255
                            }
                            LyricsWordEffect.GLOW -> {
                                paint.shader = null
                                paint.color = applyAlpha(baseColor, rowAlpha * unlitBaseAlpha)
                                canvas.drawText(box.text, boxLeft, y, paint)
                                if (isSinging || isFullySung) {
                                    val radius = (if (isSinging) 13f * sinWave else 5f) * density
                                    paint.setShadowLayer(radius, 0f, 0f, applyAlpha(glowColor, rowAlpha * 0.85f))
                                    if (isFullySung && fullGradientShader != null) {
                                        paint.shader = fullGradientShader
                                        paint.alpha = (255 * rowAlpha.coerceIn(0f, 1f)).roundToInt()
                                    } else {
                                        paint.color = activeWordColor
                                    }
                                    canvas.drawText(box.text, boxLeft, y, paint)
                                    paint.clearShadowLayer()
                                    paint.shader = null
                                    paint.alpha = 255
                                }
                            }
                            else -> {
                                // Unlit upcoming text stays crisp neutral grey
                                paint.shader = null
                                paint.color = applyAlpha(baseColor, rowAlpha * unlitBaseAlpha)
                                canvas.drawText(box.text, boxLeft, y, paint)

                                if (isFullySung) {
                                    if (fullGradientShader != null) {
                                        paint.shader = fullGradientShader
                                        paint.alpha = (255 * rowAlpha.coerceIn(0f, 1f)).roundToInt()
                                    } else {
                                        paint.color = activeWordColor
                                    }
                                    canvas.drawText(box.text, boxLeft, y, paint)
                                    paint.shader = null
                                    paint.alpha = 255
                                } else if (isSinging) {
                                    val glowRadius = if (isKaraokeSweepStyle) {
                                        11f * density * (0.30f + 0.70f * sinWave)
                                    } else {
                                        0f
                                    }
                                    if (glowRadius > 0.5f) {
                                        paint.setShadowLayer(
                                            glowRadius,
                                            0f,
                                            0f,
                                            applyAlpha(glowColor, rowAlpha * 0.55f)
                                        )
                                    }
                                    drawFeatheredSweep(
                                        canvas = canvas,
                                        text = box.text,
                                        boxLeft = boxLeft,
                                        baselineY = y,
                                        boxWidth = box.width,
                                        progress = wordProgress,
                                        isRtl = layout.isRtl,
                                        gradientStops = activeGradientStops,
                                        solidFallbackColor = activeWordColor,
                                        alpha = rowAlpha,
                                        paint = paint,
                                        glowSweep = isKaraokeSweepStyle
                                    )
                                    if (glowRadius > 0.5f) paint.clearShadowLayer()
                                }
                            }
                        }
                        canvas.restore()
                    } else {
                        // Line-only highlight (SYNCED / SIMPLE / Word effect == NONE)
                        canvas.save()
                        if (rowOffsetY != 0f) canvas.translate(0f, rowOffsetY)
                        if (fullGradientShader != null) {
                            paint.shader = fullGradientShader
                            paint.alpha = (255 * rowAlpha.coerceIn(0f, 1f)).roundToInt()
                        } else {
                            paint.shader = null
                            paint.color = applyAlpha(accentColor, rowAlpha)
                        }
                        canvas.drawText(box.text, boxLeft, y, paint)
                        paint.shader = null
                        paint.alpha = 255
                        canvas.restore()
                    }
                }
                y += rowHeight
            }
        } else {
            layout.inactiveRows.forEach { row ->
                inactivePaint.color = applyAlpha(baseColor, effectiveAlpha)
                row.boxes.forEach { box ->
                    canvas.drawText(box.text, horizontalPadding + box.x, y, inactivePaint)
                }
                y += rowHeight
            }
        }

        if (layout.romLines.isNotEmpty()) {
            translationPaint.color = applyAlpha(
                if (isActive) accentColor else baseColor,
                if (isActive) effectiveAlpha * 0.85f else effectiveAlpha * 0.52f
            )
            val romLineHeight = translationPaint.textSize * 1.35f
            var romY = top + layout.romTop + translationPaint.textSize
            val romRight = width - horizontalPadding
            val romCenter = width * 0.5f
            layout.romLines.forEach { romLine ->
                val textW = translationPaint.measureText(romLine)
                val romX = when (themeConfig.alignment) {
                    LyricsAlignment.LEFT -> if (layout.isRtl) romRight - textW else horizontalPadding
                    LyricsAlignment.CENTER -> romCenter - textW * 0.5f
                    LyricsAlignment.RIGHT -> romRight - textW
                }
                canvas.drawText(romLine, romX, romY, translationPaint)
                romY += romLineHeight
            }
        }

        if (isActive && doc.isInstrumentalBreak(pos)) {
            val dotRadius = 3.2f * density
            val dotSpacing = 16f * density
            val indicatorY = if (layout.romLines.isNotEmpty()) {
                top + layout.romTop + translationPaint.textSize * 1.35f * layout.romLines.size + 12f * density
            } else {
                y + 10f * density
            }
            val startX = when (themeConfig.alignment) {
                LyricsAlignment.LEFT -> if (layout.isRtl) width - horizontalPadding - (2 * dotSpacing) else horizontalPadding + dotRadius
                LyricsAlignment.CENTER -> width * 0.5f - dotSpacing
                LyricsAlignment.RIGHT -> width - horizontalPadding - (2 * dotSpacing)
            }
            val now = SystemClock.uptimeMillis()
            for (i in 0..2) {
                val phase = ((now + i * 360L) % 2200L) / 2200.0
                val wave = ((1.0 - kotlin.math.cos(phase * 2.0 * Math.PI)) * 0.5).toFloat().coerceIn(0f, 1f)
                val dotAlpha = (effectiveAlpha * (0.28f + 0.72f * wave)).coerceIn(0f, 1f)
                val dotY = indicatorY - wave * 2.2f * density
                val dotX = startX + i * dotSpacing
                dotPaint.color = applyAlpha(accentColor, dotAlpha)
                canvas.drawCircle(dotX, dotY, dotRadius * (0.88f + 0.28f * wave), dotPaint)
            }
            postInvalidateOnAnimation()
        }

        if (isActive) {
            canvas.restore()
        }
    }

    private fun applyAlpha(color: Int, alpha: Float): Int {
        return Color.argb(
            (Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt(),
            Color.red(color),
            Color.green(color),
            Color.blue(color)
        )
    }

    /** Word-wrap [text] into lines that fit within [maxWidth] using [paint]'s metrics. */
    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val spaceW = paint.measureText(" ")
        val lines = mutableListOf<String>()
        val current = StringBuilder()
        var currentWidth = 0f
        words.forEach { word ->
            val wordW = paint.measureText(word)
            if (current.isEmpty()) {
                current.append(word)
                currentWidth = wordW
            } else if (currentWidth + spaceW + wordW <= maxWidth) {
                current.append(' ').append(word)
                currentWidth += spaceW + wordW
            } else {
                lines.add(current.toString())
                current.clear().append(word)
                currentWidth = wordW
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
        return lines
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (document == null) return super.onTouchEvent(event)

        if (mode == LyricsDisplayMode.SIMPLE) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                onLyricsClickListener?.invoke()
            }
            return super.onTouchEvent(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelScrollAnimation()
                cancelSnap()
                stopFling()
                // A touch-hold without movement must still stop playback-driven scrolling
                // under the finger until the hold ends.
                markUserScrolling()
                downX = event.x
                downY = event.y
                downTime = SystemClock.uptimeMillis()
                lastTouchY = event.y
                directionAnchorY = event.y
                lastMoveDir = 0
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dy = event.y - lastTouchY
                val totalDy = abs(event.y - downY)
                val totalDx = abs(event.x - downX)
                if (!isDragging && (totalDy > touchSlop || totalDx > touchSlop)) {
                    isDragging = true
                }
                lastTouchY = event.y
                if (isDragging) {
                    scrollY = (scrollY - dy).coerceIn(0f, maxScroll)
                    markUserScrolling()
                    if (dy > 0.5f && lastMoveDir != 1) {
                        lastMoveDir = 1
                        directionAnchorY = event.y
                    } else if (dy < -0.5f && lastMoveDir != -1) {
                        lastMoveDir = -1
                        directionAnchorY = event.y
                    }
                    val deltaSinceAnchor = event.y - directionAnchorY
                    if (deltaSinceAnchor > touchSlop * 1.4f) {
                        directionAnchorY = event.y
                        onScrollDirectionListener?.invoke(true)
                    } else if (deltaSinceAnchor < -touchSlop * 1.1f) {
                        directionAnchorY = event.y
                        onScrollDirectionListener?.invoke(false)
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val velocityY = finishVelocityTracking(event)
                val elapsed = SystemClock.uptimeMillis() - downTime
                val totalDy = abs(event.y - downY)
                val totalDx = abs(event.x - downX)
                if (!isDragging && totalDy < touchSlop && totalDx < touchSlop && elapsed < 400L) {
                    val tapY = event.y + scrollY
                    val tappedLayout = lineLayouts.firstOrNull {
                        tapY >= it.top && tapY <= (it.top + it.height)
                    }
                    if (tappedLayout != null) {
                        // Tapping a line seeks to it and immediately re-anchors the list, so
                        // the tapped line lands where the playing line normally sits.
                        onLineClickListener?.invoke(tappedLayout.line)
                        anchorTo(tappedLayout)
                    } else {
                        onLyricsClickListener?.invoke()
                    }
                    performClick()
                    return true
                }
                isDragging = false
                if (abs(velocityY) > minFlingVelocity && maxScroll > 0f) {
                    // fling() expects the velocity of the scroll position, which is opposite to
                    // the finger direction.
                    startFling(-velocityY)
                } else {
                    markUserScrolling()
                    scheduleSnap()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                finishVelocityTracking(event)
                isDragging = false
                markUserScrolling()
                scheduleSnap()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun finishVelocityTracking(event: MotionEvent): Float {
        val tracker = velocityTracker ?: return 0f
        tracker.addMovement(event)
        tracker.computeCurrentVelocity(1000, maxFlingVelocity)
        val velocity = tracker.yVelocity
        tracker.recycle()
        velocityTracker = null
        return velocity
    }

    private fun markUserScrolling() {
        userScrollUntil = SystemClock.uptimeMillis() + SNAP_DELAY_MS
    }

    private fun startFling(velocityY: Float) {
        cancelScrollAnimation()
        cancelSnap()
        flingScroller.forceFinished(true)
        flingScroller.fling(
            0,
            scrollY.roundToInt(),
            0,
            velocityY.roundToInt(),
            0,
            0,
            0,
            max(0, maxScroll.roundToInt())
        )
        isFlinging = true
        markUserScrolling()
        if (velocityY > minFlingVelocity) {
            onScrollDirectionListener?.invoke(false)
        } else if (velocityY < -minFlingVelocity) {
            onScrollDirectionListener?.invoke(true)
        }
        val runnable = object : Runnable {
            override fun run() {
                if (!isFlinging) return
                if (flingScroller.computeScrollOffset()) {
                    scrollY = flingScroller.currY.toFloat().coerceIn(0f, maxScroll)
                    markUserScrolling()
                    invalidate()
                    postOnAnimation(this)
                } else {
                    isFlinging = false
                    flingRunnable = null
                    scheduleSnap()
                    invalidate()
                }
            }
        }
        flingRunnable = runnable
        postOnAnimation(runnable)
    }

    private fun stopFling() {
        isFlinging = false
        flingRunnable?.let(::removeCallbacks)
        flingRunnable = null
        flingScroller.forceFinished(true)
    }

    private fun cancelFling() {
        stopFling()
    }

    private fun scheduleSnap() {
        if (document?.isSynced != true) return
        cancelSnap()
        val delay = (userScrollUntil - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        val runnable = Runnable { snapIfIdle() }
        snapRunnable = runnable
        postDelayed(runnable, delay)
    }

    private fun cancelSnap() {
        snapRunnable?.let(::removeCallbacks)
        snapRunnable = null
    }

    private fun snapIfIdle() {
        snapRunnable = null
        if (isDragging || isFlinging) {
            scheduleSnap()
            return
        }
        val remaining = userScrollUntil - SystemClock.uptimeMillis()
        if (remaining > 0L) {
            val runnable = Runnable { snapIfIdle() }
            snapRunnable = runnable
            postDelayed(runnable, remaining)
            return
        }
        animateToActive(SNAP_ANIMATION_MS)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        cancelScrollAnimation()
        stopFling()
        cancelSnap()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }

    private data class LineLayout(
        val index: Int,
        val line: LyricsLine,
        val rows: List<Row>,
        val inactiveRows: List<Row>,
        val top: Float,
        val height: Float,
        val romanization: String? = null,
        val romLines: List<String> = emptyList(),
        /** Distance from [top] to where the romanization block starts. */
        val romTop: Float = 0f,
        /** Total grapheme count of [rows], used by the line-synced karaoke fallback. */
        val totalGraphemes: Int = 0,
        val isRtl: Boolean = false
    )

    private data class Row(val boxes: List<Box>, val graphemes: Int)

    private data class Box(
        val text: String,
        val wordIndex: Int,
        val x: Float,
        val width: Float,
        val startMs: Long?,
        val endMs: Long?,
        val graphemes: Int
    )

    private companion object {
        /** Hold time after the last gesture frame before snapping back. */
        const val SNAP_DELAY_MS = 4500L

        /** Snap-back completes inside one second after the user stops. */
        const val SNAP_ANIMATION_MS = 320L
        const val FOLLOW_ANIMATION_MS = 420L
        const val FOCUS_ANIMATION_MS = 280L
    }
}
