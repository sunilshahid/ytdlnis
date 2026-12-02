package com.deniscerri.ytdl.ui.play

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.widget.NestedScrollView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.chapters.SponsorBlockActionMode
import com.deniscerri.ytdl.playback.chapters.SponsorBlockCategory
import com.deniscerri.ytdl.playback.chapters.SponsorBlockPrefs
import com.deniscerri.ytdl.playback.chapters.SponsorSegment
import com.deniscerri.ytdl.playback.model.PlaybackChapter
import com.deniscerri.ytdl.playback.model.PlaybackExtrasCodec
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import java.util.Locale

object VideoPlayerOverlays {
    const val PREF_SUB_ENABLED = "video_subtitles_enabled"
    const val PREF_SUB_LANG = "video_subtitles_preferred_lang"
    const val PREF_SUB_SIZE = "video_subtitle_text_size"
    const val PREF_SUB_BG = "video_subtitle_bg_mode"
    const val PREF_SUB_CUSTOM_URI = "video_subtitle_custom_uri"
    const val PREF_SUB_EMBEDDED_STYLES = "video_subtitle_apply_embedded_styles"

    fun applySubtitleStyle(playerView: PlayerView, context: Context) {
        val subtitleView = playerView.subtitleView ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val sizePreset = prefs.getInt(PREF_SUB_SIZE, 1).coerceIn(0, 2)
        val bgPreset = prefs.getInt(PREF_SUB_BG, 1).coerceIn(0, 2)
        val applyEmbedded = prefs.getBoolean(PREF_SUB_EMBEDDED_STYLES, true)

        val fraction = when (sizePreset) {
            0 -> 0.042f
            2 -> 0.068f
            else -> 0.0533f
        }
        val (bgColor, edgeType, edgeColor) = when (bgPreset) {
            0 -> Triple(Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK)
            2 -> Triple(Color.argb(230, 0, 0, 0), CaptionStyleCompat.EDGE_TYPE_NONE, Color.TRANSPARENT)
            else -> Triple(Color.argb(140, 0, 0, 0), CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, Color.BLACK)
        }

        subtitleView.setFractionalTextSize(fraction)
        subtitleView.setApplyEmbeddedStyles(applyEmbedded)
        subtitleView.setApplyEmbeddedFontSizes(applyEmbedded)
        subtitleView.setStyle(
            CaptionStyleCompat(
                Color.WHITE,
                bgColor,
                Color.TRANSPARENT,
                edgeType,
                edgeColor,
                Typeface.SANS_SERIF
            )
        )
    }

    fun applyPreferredSubtitleSelection(player: Player?, context: Context) {
        val controller = player ?: return
        if (!controller.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val hasEnabledPref = prefs.contains(PREF_SUB_ENABLED)
        val enabled = prefs.getBoolean(PREF_SUB_ENABLED, false)
        val lang = prefs.getString(PREF_SUB_LANG, null)?.takeIf { it.isNotBlank() }
        val customUri = prefs.getString(PREF_SUB_CUSTOM_URI, null)?.takeIf { it.isNotBlank() }

        val textGroups = controller.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }

        if (!customUri.isNullOrBlank()) {
            val target = textGroups.firstNotNullOfOrNull { group ->
                (0 until group.length).firstOrNull { idx ->
                    val f = group.getTrackFormat(idx)
                    f.id == customUri || f.label == customUri
                }?.let { trackIdx -> group to trackIdx }
            }
            if (target != null) {
                val (group, trackIdx) = target
                controller.trackSelectionParameters = controller.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIdx))
                    .build()
                prefs.edit().remove(PREF_SUB_CUSTOM_URI).apply()
                return
            }
        }

        val builder = controller.trackSelectionParameters.buildUpon()
        if (hasEnabledPref && !enabled) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
            controller.trackSelectionParameters = builder.build()
        } else if (enabled) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            if (lang != null) builder.setPreferredTextLanguage(lang)
            val anySelected = textGroups.any { group ->
                (0 until group.length).any { group.isTrackSelected(it) }
            }
            if (!anySelected && textGroups.isNotEmpty()) {
                val targetGroup = textGroups.firstOrNull { group ->
                    (0 until group.length).any { lang != null && group.getTrackFormat(it).language == lang }
                } ?: textGroups.first()
                val targetIdx = (0 until targetGroup.length).firstOrNull {
                    lang != null && targetGroup.getTrackFormat(it).language == lang
                } ?: 0
                builder.setOverrideForType(TrackSelectionOverride(targetGroup.mediaTrackGroup, targetIdx))
            }
            controller.trackSelectionParameters = builder.build()
        }
    }

    fun hasTextTracks(player: Player?): Boolean {
        val tracks = player?.currentTracks ?: return false
        return tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
    }

    fun isSubtitleActive(player: Player?): Boolean {
        val tracks = player?.currentTracks ?: return false
        if (player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return false
        return tracks.groups.any { group ->
            group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any { group.isTrackSelected(it) }
        }
    }

    /**
     * Syncs the chapter pill, the segmented seekbar and their visibility with the HUD.
     *
     * The pill is part of the bottom bar, so it must follow the controller exactly: it is only
     * shown while the controls are visible, and never when the screen is locked (the controller
     * is detached in that case, which hides the whole overlay).
     */
    fun updateChapterUi(
        playerView: PlayerView,
        chapters: List<PlaybackChapter>,
        positionMs: Long,
        durationMs: Long,
        controlsVisible: Boolean
    ) {
        val chapterBar = playerView.findViewById<View>(R.id.video_chapter_bar)
        val chapterPill: TextView? = playerView.findViewById(R.id.video_chapter_pill)
        val timeBar: ChapterTimeBar? = playerView.findViewById(R.id.exo_progress)

        timeBar?.setChapterStarts(chapters.map { it.startMs }, durationMs)

        if (chapters.isEmpty()) {
            chapterBar?.visibility = View.GONE
            return
        }

        chapterBar?.visibility = if (controlsVisible) View.VISIBLE else View.GONE
        if (!controlsVisible) return

        val activeIndex = PlaybackExtrasCodec.findActiveChapterIndex(chapters, positionMs)
            .coerceIn(0, chapters.lastIndex)
        val title = SponsorBlockCategory.cleanChapterTitle(chapters[activeIndex].title)
        if (chapterPill?.text?.toString() != title) {
            chapterPill?.text = title
        }
    }

    fun showSubtitlesSheet(
        context: Context,
        player: Player?,
        playerView: PlayerView,
        onImportSubtitle: (() -> Unit)? = null,
        onSelectionChanged: () -> Unit
    ) {
        val controller = player ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val dialog = BottomSheetDialog(context)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        val rootScroll = androidx.core.widget.NestedScrollView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isFillViewport = true
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 24))
        }
        rootScroll.addView(container)

        val header = TextView(context).apply {
            text = context.getString(R.string.subtitles)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(context, 12))
        }
        container.addView(header)

        val tracksList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(tracksList)

        val accentColor = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Color.WHITE)
        val textColor = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val mutedColor = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)

        val textGroups = controller.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
        val textDisabled = controller.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val anySelected = !textDisabled && textGroups.any { group ->
            (0 until group.length).any { group.isTrackSelected(it) }
        }

        fun addTrackRow(title: String, selected: Boolean, onClick: () -> Unit) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val outValue = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
                setBackgroundResource(outValue.resourceId)
                setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
                setOnClickListener {
                    onClick()
                    dialog.dismiss()
                }
            }
            val label = TextView(context).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(if (selected) accentColor else textColor)
                if (selected) setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val check = TextView(context).apply {
                text = if (selected) "✓" else ""
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(accentColor)
            }
            row.addView(label)
            row.addView(check)
            tracksList.addView(row)
        }

        if (onImportSubtitle != null) {
            val importRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val outValue = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
                setBackgroundResource(outValue.resourceId)
                setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
                setOnClickListener {
                    dialog.dismiss()
                    onImportSubtitle()
                }
            }
            val plusIcon = ImageView(context).apply {
                setImageResource(R.drawable.ic_plus)
                setColorFilter(accentColor)
                layoutParams = LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)).apply {
                    marginEnd = dp(context, 12)
                }
            }
            val importLabel = TextView(context).apply {
                text = context.getString(R.string.subtitles_import_external)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(accentColor)
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            importRow.addView(plusIcon)
            importRow.addView(importLabel)
            tracksList.addView(importRow)
        }

        addTrackRow(context.getString(R.string.subtitles_off), !anySelected) {
            prefs.edit().putBoolean(PREF_SUB_ENABLED, false).apply()
            if (controller.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
                controller.trackSelectionParameters = controller.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .build()
            }
            onSelectionChanged()
        }

        if (textGroups.isEmpty()) {
            tracksList.addView(
                TextView(context).apply {
                    text = context.getString(R.string.subtitles_none_available)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(mutedColor)
                    setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8))
                }
            )
        } else {
            textGroups.forEach { group ->
                for (trackIdx in 0 until group.length) {
                    val format = group.getTrackFormat(trackIdx)
                    val lang = format.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
                    val langDisplay = lang?.let {
                        runCatching { Locale.forLanguageTag(it.replace('_', '-')).displayName }.getOrNull()
                    }?.takeIf { it.isNotBlank() }
                    val label = format.label?.takeIf { it.isNotBlank() }
                        ?: langDisplay
                        ?: lang?.uppercase(Locale.ROOT)
                        ?: "Track ${trackIdx + 1}"
                    val selected = !textDisabled && group.isTrackSelected(trackIdx)
                    addTrackRow(label, selected) {
                        prefs.edit()
                            .putBoolean(PREF_SUB_ENABLED, true)
                            .apply { if (lang != null) putString(PREF_SUB_LANG, lang) else remove(PREF_SUB_LANG) }
                            .apply()
                        if (controller.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
                            controller.trackSelectionParameters = controller.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIdx))
                                .build()
                        }
                        applySubtitleStyle(playerView, context)
                        onSelectionChanged()
                    }
                }
            }
        }

        // Subtitle Style section
        val styleTitle = TextView(context).apply {
            text = context.getString(R.string.subtitles_style_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(context, 14), 0, dp(context, 6))
        }
        container.addView(styleTitle)

        fun buildOptionRow(labelRes: Int, options: List<Pair<Int, Int>>, prefKey: String, defaultVal: Int) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(context, 4), 0, dp(context, 4))
            }
            val labelView = TextView(context).apply {
                text = context.getString(labelRes)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(mutedColor)
                layoutParams = LinearLayout.LayoutParams(dp(context, 92), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            row.addView(labelView)
            val buttons = mutableListOf<Pair<Int, MaterialButton>>()
            fun refreshButtons(selected: Int) {
                buttons.forEach { (value, btn) ->
                    btn.setTextColor(if (value == selected) accentColor else mutedColor)
                    btn.alpha = if (value == selected) 1f else 0.7f
                }
            }
            options.forEach { (value, textRes) ->
                val btn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = context.getString(textRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(context, 8), dp(context, 2), dp(context, 8), dp(context, 2))
                    minHeight = 0
                    minWidth = 0
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(context, 6) }
                    setOnClickListener {
                        prefs.edit().putInt(prefKey, value).apply()
                        refreshButtons(value)
                        applySubtitleStyle(playerView, context)
                    }
                }
                buttons.add(value to btn)
                row.addView(btn)
            }
            refreshButtons(prefs.getInt(prefKey, defaultVal))
            container.addView(row)
        }

        buildOptionRow(
            R.string.subtitles_size_label,
            listOf(0 to R.string.subtitles_size_small, 1 to R.string.subtitles_size_medium, 2 to R.string.subtitles_size_large),
            PREF_SUB_SIZE,
            1
        )
        buildOptionRow(
            R.string.subtitles_bg_label,
            listOf(0 to R.string.subtitles_bg_none, 1 to R.string.subtitles_bg_dim, 2 to R.string.subtitles_bg_solid),
            PREF_SUB_BG,
            1
        )

        val embeddedStylesRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 6), 0, dp(context, 4))
        }
        val embeddedStylesLabel = TextView(context).apply {
            text = context.getString(R.string.subtitles_apply_embedded_styles)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(mutedColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val embeddedStylesSwitch = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                YtdlnisTheme {
                    var checked by remember {
                        mutableStateOf(prefs.getBoolean(PREF_SUB_EMBEDDED_STYLES, true))
                    }
                    YtdlSwitch(
                        checked = checked,
                        onCheckedChange = { isChecked ->
                            checked = isChecked
                            prefs.edit().putBoolean(PREF_SUB_EMBEDDED_STYLES, isChecked).apply()
                            applySubtitleStyle(playerView, context)
                        },
                    )
                }
            }
        }
        embeddedStylesRow.addView(embeddedStylesLabel)
        embeddedStylesRow.addView(embeddedStylesSwitch)
        container.addView(embeddedStylesRow)

        dialog.setContentView(rootScroll)
        dialog.show()
    }

    private sealed class SheetTimelineItem(val startMs: Long) {
        class Regular(val chapter: PlaybackChapter, val chapterIdx: Int) : SheetTimelineItem(chapter.startMs)
        class Sponsor(val segment: SponsorSegment) : SheetTimelineItem(segment.startTimeMs)
    }

    fun showChaptersSheet(
        context: Context,
        chapters: List<PlaybackChapter>,
        currentPositionMs: Long,
        sponsorSegments: List<SponsorSegment> = emptyList(),
        onSegmentSelected: ((SponsorSegment) -> Unit)? = null,
        onOpenSponsorSettings: (() -> Unit)? = null,
        onChapterSelected: (PlaybackChapter) -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        val accentColor = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Color.WHITE)
        val textColor = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val mutedColor = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 24))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(context, 12))
        }
        val header = TextView(context).apply {
            text = context.getString(R.string.chapters_sheet_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(header)

        if (onOpenSponsorSettings != null) {
            val sbButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = context.getString(R.string.sponsorblock)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setOnClickListener {
                    dialog.dismiss()
                    onOpenSponsorSettings()
                }
            }
            headerRow.addView(sbButton)
        }
        container.addView(headerRow)

        val timelineItems = buildList {
            chapters.forEachIndexed { idx, ch -> add(SheetTimelineItem.Regular(ch, idx)) }
            sponsorSegments.forEach { seg -> add(SheetTimelineItem.Sponsor(seg)) }
        }.sortedBy { it.startMs }

        if (timelineItems.isEmpty()) {
            container.addView(
                TextView(context).apply {
                    text = context.getString(R.string.chapters_none_available)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setPadding(0, dp(context, 12), 0, dp(context, 12))
                }
            )
            dialog.setContentView(container)
            dialog.show()
            return
        }

        val scroll = NestedScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isNestedScrollingEnabled = true
        }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        container.addView(scroll)

        val activeIdx = PlaybackExtrasCodec.findActiveChapterIndex(chapters, currentPositionMs)
        var activeRowView: View? = null

        timelineItems.forEach { entry ->
            val isActive = when (entry) {
                is SheetTimelineItem.Regular -> entry.chapterIdx == activeIdx
                is SheetTimelineItem.Sponsor -> {
                    val seg = entry.segment
                    currentPositionMs >= seg.startTimeMs && currentPositionMs <= seg.endTimeMs.coerceAtLeast(seg.startTimeMs + 1000L)
                }
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val outValue = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
                setBackgroundResource(outValue.resourceId)
                setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
                setOnClickListener {
                    when (entry) {
                        is SheetTimelineItem.Regular -> onChapterSelected(entry.chapter)
                        is SheetTimelineItem.Sponsor -> {
                            onSegmentSelected?.invoke(entry.segment)
                                ?: onChapterSelected(
                                    PlaybackChapter(
                                        startMs = entry.segment.startTimeMs,
                                        endMs = entry.segment.endTimeMs,
                                        title = entry.segment.category.displayName
                                    )
                                )
                        }
                    }
                    dialog.dismiss()
                }
            }
            if (isActive && activeRowView == null) activeRowView = row

            val timeView = TextView(context).apply {
                text = PlaybackExtrasCodec.formatTimestampMs(entry.startMs)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(if (isActive) accentColor else mutedColor)
                typeface = Typeface.MONOSPACE
                layoutParams = LinearLayout.LayoutParams(dp(context, 62), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            row.addView(timeView)

            if (entry is SheetTimelineItem.Sponsor) {
                val dot = View(context).apply {
                    val dotSize = dp(context, 10)
                    layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                        marginEnd = dp(context, 8)
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(entry.segment.category.colorArgb)
                    }
                }
                row.addView(dot)
            }

            val titleText = when (entry) {
                is SheetTimelineItem.Regular -> SponsorBlockCategory.cleanChapterTitle(entry.chapter.title)
                is SheetTimelineItem.Sponsor -> entry.segment.category.displayName
            }
            val titleView = TextView(context).apply {
                text = titleText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(if (isActive) accentColor else textColor)
                if (isActive) setTypeface(typeface, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(titleView)

            if (entry is SheetTimelineItem.Sponsor) {
                val mode = SponsorBlockPrefs.getAction(context, entry.segment.category)
                val badgeView = TextView(context).apply {
                    text = if (entry.segment.category.isJumpOnly) "Highlight" else mode.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTextColor(mutedColor)
                    setPadding(dp(context, 8), 0, 0, 0)
                }
                row.addView(badgeView)
            }
            list.addView(row)
        }

        dialog.setContentView(container)
        dialog.show()
        activeRowView?.let { target ->
            scroll.post {
                scroll.smoothScrollTo(0, (target.top - dp(context, 48)).coerceAtLeast(0))
            }
        }
    }

    /**
     * ReVanced Extended style per-category SponsorBlock playback configuration sheet.
     * Supports Auto-Skip, Show Skip Button, and Off per category (`poi_highlight` is jump-only).
     */
    fun showSponsorBlockSettingsSheet(
        context: Context,
        onChanged: () -> Unit = {}
    ) {
        val dialog = BottomSheetDialog(context)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                YtdlnisTheme {
                    var version by remember { mutableIntStateOf(0) }
                    @Suppress("UNUSED_EXPRESSION")
                    version
                    var masterEnabled by remember { mutableStateOf(SponsorBlockPrefs.isPlayerEnabled(context)) }
                    val cs = MaterialTheme.colorScheme

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = context.getString(R.string.sponsorblock),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Configure how each segment behaves during video playback",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant
                                )
                            }
                            YtdlSwitch(
                                checked = masterEnabled,
                                onCheckedChange = { enabled ->
                                    masterEnabled = enabled
                                    SponsorBlockPrefs.setPlayerEnabled(context, enabled)
                                    version++
                                    onChanged()
                                }
                            )
                        }

                        Spacer(Modifier.height(2.dp))

                        SponsorBlockCategory.entries.forEach { category ->
                            val currentMode = SponsorBlockPrefs.getConfiguredAction(context, category)
                            val options = if (category.isJumpOnly) {
                                listOf(
                                    SponsorBlockActionMode.SHOW_SKIP_BUTTON to "Show Button",
                                    SponsorBlockActionMode.OFF to "Off"
                                )
                            } else {
                                listOf(
                                    SponsorBlockActionMode.AUTO_SKIP to "Auto-Skip",
                                    SponsorBlockActionMode.SHOW_SKIP_BUTTON to "Skip Button",
                                    SponsorBlockActionMode.OFF to "Off"
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alpha(if (masterEnabled) 1f else 0.5f)
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(ComposeColor(category.colorArgb))
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = category.displayName,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = category.buttonLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        options.forEach { (modeOpt, label) ->
                                            val selected = currentMode == modeOpt
                                            val catColor = ComposeColor(category.colorArgb)
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (selected) cs.primaryContainer else cs.surfaceContainer,
                                                contentColor = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (selected) catColor.copy(alpha = 0.7f) else cs.outlineVariant.copy(alpha = 0.45f)
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .clickable(enabled = masterEnabled) {
                                                        SponsorBlockPrefs.setAction(context, category, modeOpt)
                                                        version++
                                                        onChanged()
                                                    }
                                            ) {
                                                Box(
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = label,
                                                        fontSize = 12.sp,
                                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = {
                                    SponsorBlockPrefs.resetAll(context)
                                    masterEnabled = SponsorBlockPrefs.isPlayerEnabled(context)
                                    version++
                                    onChanged()
                                }
                            ) {
                                Text("Reset defaults")
                            }
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { dialog.dismiss() }) {
                                Text(context.getString(R.string.ok))
                            }
                        }
                    }
                }
            }
        }
        dialog.setContentView(composeView)
        dialog.show()
    }

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }
}
