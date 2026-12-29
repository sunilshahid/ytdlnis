package com.deniscerri.ytdl.ui.play

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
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
import com.deniscerri.ytdl.util.HapticUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import java.util.Locale
import kotlin.math.roundToInt

object VideoPlayerOverlays {
    const val PREF_SUB_ENABLED = "video_subtitles_enabled"
    const val PREF_SUB_LANG = "video_subtitles_preferred_lang"
    const val PREF_SUB_SIZE = "video_subtitle_text_size"
    const val PREF_SUB_BG = "video_subtitle_bg_mode"
    const val PREF_SUB_CUSTOM_URI = "video_subtitle_custom_uri"
    const val PREF_SUB_EMBEDDED_STYLES = "video_subtitle_apply_embedded_styles"
    const val PREF_CAPTION_PRESET = "video_caption_style_preset"
    const val PREF_CAPTION_TEXT_COLOR = "video_caption_text_color"
    const val PREF_CAPTION_BG_COLOR = "video_caption_bg_color"
    const val PREF_CAPTION_BG_OPACITY = "video_caption_bg_opacity"
    const val PREF_CAPTION_EDGE_TYPE = "video_caption_edge_type"
    const val PREF_CAPTION_FONT_SCALE = "video_caption_font_scale"

    enum class CaptionStylePreset(
        val label: String,
        val fgColor: Int,
        val bgColorArgb: Int,
        val edgeType: Int,
        val edgeColor: Int,
    ) {
        DEFAULT(
            label = "App default",
            fgColor = Color.WHITE,
            bgColorArgb = Color.argb(148, 0, 0, 0),
            edgeType = CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
            edgeColor = Color.BLACK,
        ),
        WHITE_ON_BLACK(
            label = "White on black",
            fgColor = Color.WHITE,
            bgColorArgb = Color.BLACK,
            edgeType = CaptionStyleCompat.EDGE_TYPE_NONE,
            edgeColor = Color.TRANSPARENT,
        ),
        BLACK_ON_WHITE(
            label = "Black on white",
            fgColor = Color.BLACK,
            bgColorArgb = Color.WHITE,
            edgeType = CaptionStyleCompat.EDGE_TYPE_NONE,
            edgeColor = Color.TRANSPARENT,
        ),
        YELLOW_ON_BLACK(
            label = "Yellow on black",
            fgColor = Color.YELLOW,
            bgColorArgb = Color.BLACK,
            edgeType = CaptionStyleCompat.EDGE_TYPE_NONE,
            edgeColor = Color.TRANSPARENT,
        ),
        YELLOW_ON_BLUE(
            label = "Yellow on blue",
            fgColor = Color.YELLOW,
            bgColorArgb = Color.rgb(0, 32, 128),
            edgeType = CaptionStyleCompat.EDGE_TYPE_NONE,
            edgeColor = Color.TRANSPARENT,
        ),
        CUSTOM(
            label = "Custom",
            fgColor = Color.WHITE,
            bgColorArgb = Color.argb(180, 12, 12, 16),
            edgeType = CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            edgeColor = Color.BLACK,
        ),
    }

    data class ResolvedCaptionStyle(
        val preset: CaptionStylePreset,
        val fgColor: Int,
        val bgColorWithAlpha: Int,
        val bgBaseRgb: Int,
        val bgOpacityPercent: Int,
        val edgeType: Int,
        val edgeColor: Int,
        val fontScale: Float,
        val applyEmbeddedStyles: Boolean,
    )

    data class AudioTrackOption(
        val group: Tracks.Group,
        val trackIndex: Int,
        val title: String,
        val subtitle: String,
        val isSelected: Boolean,
        val isSupported: Boolean,
    )

    /** Volatile in-RAM caption style override strictly for Vault playback sessions (never persisted to plaintext prefs, VA-M18). */
    @Volatile
    private var vaultSessionCaptionStyle: ResolvedCaptionStyle? = null

    fun clearVaultSessionCaptionStyle() {
        vaultSessionCaptionStyle = null
    }

    fun resolveCaptionStyle(prefs: SharedPreferences, isVaultSession: Boolean = false): ResolvedCaptionStyle {
        if (isVaultSession) {
            vaultSessionCaptionStyle?.let { return it }
        }
        val applyEmbedded = prefs.getBoolean(PREF_SUB_EMBEDDED_STYLES, true)
        val fontScale = if (prefs.contains(PREF_CAPTION_FONT_SCALE)) {
            prefs.getFloat(PREF_CAPTION_FONT_SCALE, 1.0f).coerceIn(0.6f, 2.5f)
        } else {
            when (prefs.getInt(PREF_SUB_SIZE, 1)) {
                0 -> 0.80f
                2 -> 1.30f
                else -> 1.0f
            }
        }

        val presetName = prefs.getString(PREF_CAPTION_PRESET, null)
        val preset = if (presetName != null) {
            runCatching { CaptionStylePreset.valueOf(presetName) }.getOrNull() ?: CaptionStylePreset.DEFAULT
        } else {
            when (prefs.getInt(PREF_SUB_BG, 1)) {
                0 -> CaptionStylePreset.CUSTOM
                2 -> CaptionStylePreset.WHITE_ON_BLACK
                else -> CaptionStylePreset.DEFAULT
            }
        }

        return when (preset) {
            CaptionStylePreset.CUSTOM -> {
                val defaultAlpha = if (presetName == null && prefs.getInt(PREF_SUB_BG, 1) == 0) 0 else 65
                val fg = prefs.getInt(PREF_CAPTION_TEXT_COLOR, Color.WHITE)
                val bgBase = prefs.getInt(PREF_CAPTION_BG_COLOR, Color.BLACK)
                val opacity = prefs.getInt(PREF_CAPTION_BG_OPACITY, defaultAlpha).coerceIn(0, 100)
                val alphaByte = (opacity * 255f / 100f).roundToInt().coerceIn(0, 255)
                val bgWithAlpha = Color.argb(alphaByte, Color.red(bgBase), Color.green(bgBase), Color.blue(bgBase))
                val edge = prefs.getInt(
                    PREF_CAPTION_EDGE_TYPE,
                    if (opacity == 0) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
                )
                val edgeColor = if (edge == CaptionStyleCompat.EDGE_TYPE_NONE) {
                    Color.TRANSPARENT
                } else if (ColorUtils.calculateLuminance(fg) < 0.25) {
                    Color.WHITE
                } else {
                    Color.BLACK
                }
                ResolvedCaptionStyle(
                    preset = preset,
                    fgColor = fg,
                    bgColorWithAlpha = bgWithAlpha,
                    bgBaseRgb = bgBase,
                    bgOpacityPercent = opacity,
                    edgeType = edge,
                    edgeColor = edgeColor,
                    fontScale = fontScale,
                    applyEmbeddedStyles = applyEmbedded,
                )
            }
            else -> {
                val opacityPct = (Color.alpha(preset.bgColorArgb) * 100f / 255f).roundToInt().coerceIn(0, 100)
                ResolvedCaptionStyle(
                    preset = preset,
                    fgColor = preset.fgColor,
                    bgColorWithAlpha = preset.bgColorArgb,
                    bgBaseRgb = Color.rgb(
                        Color.red(preset.bgColorArgb),
                        Color.green(preset.bgColorArgb),
                        Color.blue(preset.bgColorArgb),
                    ),
                    bgOpacityPercent = opacityPct,
                    edgeType = preset.edgeType,
                    edgeColor = preset.edgeColor,
                    fontScale = fontScale,
                    applyEmbeddedStyles = applyEmbedded,
                )
            }
        }
    }

    fun applySubtitleStyle(
        playerView: PlayerView,
        context: Context,
        overrideSubtitleView: SubtitleView? = null,
        isVaultSession: Boolean = false,
    ) {
        applySubtitleStyle(overrideSubtitleView ?: playerView.subtitleView, context, isVaultSession)
    }

    fun applySubtitleStyle(subtitleView: SubtitleView?, context: Context, isVaultSession: Boolean = false) {
        val target = subtitleView ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val style = resolveCaptionStyle(prefs, isVaultSession = isVaultSession)
        val dm = context.resources.displayMetrics
        val viewW = target.width.takeIf { it > 0 } ?: dm.widthPixels
        val viewH = target.height.takeIf { it > 0 } ?: dm.heightPixels
        val isPortrait = viewH > viewW
        // Because our viewport-mounted SubtitleView spans MATCH_PARENT on PlayerView (to prevent
        // zoom clipping), Media3's default setFractionalTextSize multiplies 0.0533f against the
        // full portrait screen height (~2x landscape height), producing huge 4-line captions.
        // Scale against ~78% of viewport width in portrait (~15–17sp at 1.0x) and full height in
        // landscape (~19–22sp at 1.0x), keeping consistent readable captions across Fit/Zoom/PiP.
        val referenceHeightPx = if (isPortrait) {
            minOf(viewH.toFloat(), viewW.toFloat() * 0.78f)
        } else {
            viewH.toFloat()
        }
        val minTextPx = 8f * dm.density
        val textSizePx = (referenceHeightPx * SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * style.fontScale)
            .coerceAtLeast(minTextPx)
        target.setFixedTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
        target.setApplyEmbeddedStyles(style.applyEmbeddedStyles)
        // Embedded fractional cue font sizes would still multiply against full portrait height.
        target.setApplyEmbeddedFontSizes(style.applyEmbeddedStyles && !isPortrait)
        target.setStyle(
            CaptionStyleCompat(
                style.fgColor,
                style.bgColorWithAlpha,
                Color.TRANSPARENT,
                style.edgeType,
                style.edgeColor,
                Typeface.SANS_SERIF
            )
        )
    }

    /**
     * Mounts a viewport-bounded [SubtitleView] directly inside [playerView] right above
     * `exo_content_frame` (and below playback controls/overlays), hiding the built-in subtitle view
     * that lives inside `AspectRatioFrameLayout`.
     *
     * Media3's built-in `exo_subtitles` is a child of `AspectRatioFrameLayout`, so switching to
     * `RESIZE_MODE_ZOOM` expands `AspectRatioFrameLayout` beyond the visible screen and cuts off
     * subtitles at the bottom or left/right edges while inflating fractional font size. Mounting
     * our [SubtitleView] directly on [playerView] keeps captions strictly inside the visible screen
     * with consistent sizing across Fit, Zoom, and Stretch modes.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun mountViewportSubtitleView(
        playerView: PlayerView,
        context: Context,
        isVaultSession: Boolean = false,
    ): SubtitleView {
        playerView.subtitleView?.let { builtIn ->
            builtIn.setCues(emptyList())
            builtIn.visibility = View.GONE
        }

        // Reuse if already mounted on this PlayerView instance
        (playerView.findViewWithTag<View>("ytdl_viewport_subtitles") as? SubtitleView)?.let { existing ->
            return existing
        }

        val contentFrame = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
        val insertIndex = if (contentFrame != null && contentFrame.parent === playerView) {
            playerView.indexOfChild(contentFrame) + 1
        } else {
            val controller = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_controller)
            if (controller != null && controller.parent === playerView) {
                playerView.indexOfChild(controller)
            } else {
                playerView.childCount
            }
        }

        val density = context.resources.displayMetrics.density
        val baseHorizontalPadPx = (16f * density).toInt()
        val baseVerticalPadPx = (8f * density).toInt()

        val customSub = SubtitleView(context).apply {
            id = View.generateViewId()
            tag = "ytdl_viewport_subtitles"
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setPadding(baseHorizontalPadPx, baseVerticalPadPx, baseHorizontalPadPx, baseVerticalPadPx)
            setBottomPaddingFraction(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
            isClickable = false
            isFocusable = false
        }

        // Recompute pixel text size whenever dimensions change (first layout, rotation, PiP/multi-window)
        customSub.addOnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val newW = right - left
            val newH = bottom - top
            val oldW = oldRight - oldLeft
            val oldH = oldBottom - oldTop
            if ((newW != oldW || newH != oldH) && newW > 0 && newH > 0) {
                view.post { applySubtitleStyle(view as SubtitleView, view.context, isVaultSession = isVaultSession) }
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(customSub) { view, insets ->
            val cutout = insets.displayCutout
            val leftPad = maxOf(baseHorizontalPadPx, (cutout?.safeInsetLeft ?: 0) + (8f * density).toInt())
            val rightPad = maxOf(baseHorizontalPadPx, (cutout?.safeInsetRight ?: 0) + (8f * density).toInt())
            val topPad = maxOf(baseVerticalPadPx, (cutout?.safeInsetTop ?: 0) + (4f * density).toInt())
            val bottomPad = maxOf(baseVerticalPadPx, (cutout?.safeInsetBottom ?: 0) + (4f * density).toInt())
            view.setPadding(leftPad, topPad, rightPad, bottomPad)
            insets
        }

        playerView.addView(customSub, insertIndex)
        ViewCompat.requestApplyInsets(customSub)
        return customSub
    }

    /**
     * Normalizes horizontal alignment and anchor to center so YouTube WebVTT cues that specify
     * `align:start position:0%` always render centered cleanly, and clamps extreme fractional
     * vertical line coordinates so captions never clip off the bottom or top screen edge.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun centerSubtitleCues(cues: List<Cue>): List<Cue> {
        if (cues.isEmpty()) return cues
        return cues.map { cue ->
            val builder = cue.buildUpon()
                .setTextAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMultiRowAlignment(Layout.Alignment.ALIGN_CENTER)
                .setPosition(0.5f)
                .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .setSize(Cue.DIMEN_UNSET)

            if (cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line != Cue.DIMEN_UNSET) {
                when {
                    cue.line > 0.90f -> {
                        builder.setLine(0.90f, Cue.LINE_TYPE_FRACTION)
                        builder.setLineAnchor(Cue.ANCHOR_TYPE_END)
                    }
                    cue.line < 0.05f -> {
                        builder.setLine(0.05f, Cue.LINE_TYPE_FRACTION)
                        builder.setLineAnchor(Cue.ANCHOR_TYPE_START)
                    }
                }
            }
            builder.build()
        }
    }

    fun getActiveAudioTrackLabel(player: Player?, useGlobalPlaybackState: Boolean = true): String {
        if (useGlobalPlaybackState) {
            val pbState = com.deniscerri.ytdl.playback.PlaybackController.state.value
            if (pbState.audioTracks.size > 1) {
                val active = pbState.audioTracks.firstOrNull { it.formatId == pbState.activeAudioTrackId }
                    ?: pbState.audioTracks.firstOrNull { it.isDefault }
                    ?: pbState.audioTracks.first()
                return active.label
            }
        }
        val tracks = getAudioTracks(player)
        if (tracks.isEmpty()) return "Unavailable"
        return tracks.firstOrNull { it.isSelected }?.title ?: tracks.first().title
    }

    fun getActiveSubtitleLabel(player: Player?, context: Context): String {
        val controller = player ?: return context.getString(R.string.subtitles_off)
        if (controller.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
            return context.getString(R.string.subtitles_off)
        }
        val textGroups = controller.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
        textGroups.forEach { group ->
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) {
                    val fmt = group.getTrackFormat(i)
                    val lang = fmt.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
                    val langDisplay = lang?.let {
                        runCatching { Locale.forLanguageTag(it.replace('_', '-')).displayName }.getOrNull()
                    }?.takeIf { it.isNotBlank() }
                    return fmt.label?.takeIf { it.isNotBlank() }
                        ?: langDisplay
                        ?: lang?.uppercase(Locale.ROOT)
                        ?: "On"
                }
            }
        }
        return context.getString(R.string.subtitles_off)
    }

    fun getAudioTracks(player: Player?): List<AudioTrackOption> {
        val controller = player ?: return emptyList()
        val groups = controller.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
        if (groups.isEmpty()) return emptyList()

        val result = ArrayList<AudioTrackOption>()
        var ordinal = 0
        groups.forEach { group ->
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val (title, subtitle) = formatAudioTrackDisplay(format, ordinal)
                result.add(
                    AudioTrackOption(
                        group = group,
                        trackIndex = i,
                        title = title,
                        subtitle = subtitle,
                        isSelected = group.isTrackSelected(i),
                        isSupported = group.isTrackSupported(i),
                    )
                )
                ordinal++
            }
        }
        return result
    }

    private fun formatAudioTrackDisplay(format: Format, ordinal: Int): Pair<String, String> {
        val rawLang = format.language?.trim()?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
        val localeName = rawLang?.let { tag ->
            val locale = Locale.forLanguageTag(tag)
            val name = locale.getDisplayLanguage(Locale.getDefault())
            if (name.isNotBlank() && !name.equals(tag, ignoreCase = true)) {
                name.replaceFirstChar { ch -> ch.titlecase(Locale.getDefault()) }
            } else {
                tag.uppercase(Locale.getDefault())
            }
        }
        val customLabel = format.label?.trim()?.takeIf { it.isNotEmpty() }
        val roleBadge = when {
            (format.roleFlags and C.ROLE_FLAG_DUB) != 0 -> "Dub"
            (format.roleFlags and C.ROLE_FLAG_COMMENTARY) != 0 -> "Commentary"
            (format.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 -> "Audio Description"
            (format.roleFlags and C.ROLE_FLAG_MAIN) != 0 || (format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0 -> "Original"
            else -> null
        }

        val baseTitle = when {
            customLabel != null && localeName != null -> {
                if (customLabel.contains(localeName, ignoreCase = true)) {
                    customLabel
                } else {
                    "$localeName · $customLabel"
                }
            }
            localeName != null -> localeName
            customLabel != null -> customLabel
            else -> "Audio track ${ordinal + 1}"
        }
        val title = if (roleBadge != null && !baseTitle.contains(roleBadge, ignoreCase = true)) {
            "$baseTitle ($roleBadge)"
        } else {
            baseTitle
        }

        val chText = when (format.channelCount) {
            1 -> "Mono"
            2 -> "Stereo"
            6 -> "5.1"
            8 -> "7.1"
            else -> if (format.channelCount > 0) "${format.channelCount} ch" else null
        }
        val bitrateText = if (format.bitrate > 0) "${(format.bitrate / 1000f).roundToInt()} kbps" else null
        val codecText = when (format.sampleMimeType) {
            "audio/mp4a-latm" -> "AAC"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/ac3" -> "AC3"
            "audio/eac3", "audio/eac3-joc" -> "E-AC3"
            "audio/flac" -> "FLAC"
            "audio/mpeg" -> "MP3"
            else -> null
        }
        val spec = listOfNotNull(chText, bitrateText, codecText).joinToString(" · ")
        return title to spec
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

    fun computeChapterJumpMs(chapters: List<PlaybackChapter>, positionMs: Long, delta: Int): Long? {
        if (chapters.isEmpty()) return null
        val activeIdx = PlaybackExtrasCodec.findActiveChapterIndex(chapters, positionMs).coerceIn(0, chapters.lastIndex)
        val targetIdx = if (delta < 0) {
            if (positionMs - chapters[activeIdx].startMs > 3_000L || activeIdx == 0) {
                activeIdx
            } else {
                activeIdx - 1
            }
        } else {
            (activeIdx + delta).coerceIn(0, chapters.lastIndex)
        }
        return chapters[targetIdx].startMs
    }

    fun showSubtitlesSheet(
        context: Context,
        player: Player?,
        playerView: PlayerView,
        subtitleViewOverride: SubtitleView? = null,
        onImportSubtitle: (() -> Unit)? = null,
        secureWindow: Boolean = false,
        isVaultSession: Boolean = false,
        onSubtitlePreferenceChanged: ((enabled: Boolean, lang: String?) -> Unit)? = null,
        onDialogVisibilityChange: ((Boolean) -> Unit)? = null,
        onDialogCreated: ((BottomSheetDialog) -> Unit)? = null,
        onUserInteraction: (() -> Unit)? = null,
        onSelectionChanged: () -> Unit
    ) {
        val controller = player ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val dialog = BottomSheetDialog(context)
        if (isVaultSession || secureWindow) {
            com.deniscerri.ytdl.vault.VaultRuntimeGuard.hardenWindow(
                dialog.window,
                protectScreenshots = secureWindow
            )
        }
        dialog.behavior.skipCollapsed = true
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
                    onUserInteraction?.invoke()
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
            if (isVaultSession) {
                onSubtitlePreferenceChanged?.invoke(false, null)
            } else {
                prefs.edit().putBoolean(PREF_SUB_ENABLED, false).apply()
            }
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
                        if (isVaultSession) {
                            onSubtitlePreferenceChanged?.invoke(true, lang)
                        } else {
                            prefs.edit()
                                .putBoolean(PREF_SUB_ENABLED, true)
                                .apply { if (lang != null) putString(PREF_SUB_LANG, lang) else remove(PREF_SUB_LANG) }
                                .apply()
                        }
                        if (controller.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
                            controller.trackSelectionParameters = controller.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIdx))
                                .build()
                        }
                        applySubtitleStyle(playerView, context, subtitleViewOverride, isVaultSession = isVaultSession)
                        onSelectionChanged()
                    }
                }
            }
        }

        // Modern dark glass/M3 Caption Style Picker (Aa Presets + Custom Drawer + Font Scale)
        val captionStyleCompose = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                YtdlnisTheme {
                    CaptionStylePickerSection(
                        prefs = prefs,
                        isVaultSession = isVaultSession,
                        onStyleUpdated = {
                            onUserInteraction?.invoke()
                            applySubtitleStyle(playerView, context, subtitleViewOverride, isVaultSession = isVaultSession)
                        },
                    )
                }
            }
        }
        container.addView(captionStyleCompose)

        dialog.setContentView(rootScroll)
        onDialogCreated?.invoke(dialog)
        onDialogVisibilityChange?.invoke(true)
        dialog.setOnDismissListener { onDialogVisibilityChange?.invoke(false) }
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
        secureWindow: Boolean = false,
        onChanged: () -> Unit = {}
    ) {
        val dialog = BottomSheetDialog(context)
        if (secureWindow) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                YtdlnisTheme {
                    com.deniscerri.ytdl.ui.compose.play.PlayerM3BottomSheetContainer {
                        var version by remember { mutableIntStateOf(0) }
                        @Suppress("UNUSED_EXPRESSION")
                        version
                        var masterEnabled by remember { mutableStateOf(SponsorBlockPrefs.isPlayerEnabled(context)) }
                        val cs = MaterialTheme.colorScheme
                        val scrollState = rememberScrollState()
                        val nestedScrollInterop = rememberNestedScrollInteropConnection()
                        LaunchedEffect(scrollState.canScrollBackward) {
                            dialog.behavior.isDraggable = !scrollState.canScrollBackward
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .nestedScroll(nestedScrollInterop)
                                .verticalScroll(scrollState)
                                .navigationBarsPadding()
                                .padding(horizontal = 18.dp, vertical = 10.dp),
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
                                    SponsorBlockActionMode.AUTO_FADE_10S to "10s Fade",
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
        }
        dialog.setContentView(composeView)
        dialog.applyTransparentSheetBackground()
        dialog.show()
    }

    /**
     * Multi-language audio track switcher sheet (`C.TRACK_TYPE_AUDIO`).
     * Supports switching tracks seamlessly without restarting playback and handles single-track streams gracefully.
     */
    fun showAudioTrackSheet(
        context: Context,
        player: Player?,
        useGlobalPlaybackState: Boolean = true,
        secureWindow: Boolean = false,
        isVaultSession: Boolean = false,
        onDialogVisibilityChange: ((Boolean) -> Unit)? = null,
        onDialogCreated: ((BottomSheetDialog) -> Unit)? = null,
        onUserInteraction: (() -> Unit)? = null,
        onSelectionChanged: () -> Unit = {},
    ) {
        val controller = player ?: return
        val dialog = BottomSheetDialog(context)
        if (isVaultSession || secureWindow) {
            com.deniscerri.ytdl.vault.VaultRuntimeGuard.hardenWindow(
                dialog.window,
                protectScreenshots = secureWindow
            )
        }
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        val pbState = com.deniscerri.ytdl.playback.PlaybackController.state.value
        val ytAudioTracks = if (useGlobalPlaybackState) pbState.audioTracks else emptyList()
        val useYouTubeDubs = ytAudioTracks.size > 1
        val tracks = if (useYouTubeDubs) emptyList() else getAudioTracks(controller)
        val totalCount = if (useYouTubeDubs) ytAudioTracks.size else tracks.size
        val singleTrackOnly = totalCount <= 1

        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                YtdlnisTheme {
                    com.deniscerri.ytdl.ui.compose.play.PlayerM3BottomSheetContainer {
                        val cs = MaterialTheme.colorScheme
                        val view = androidx.compose.ui.platform.LocalView.current
                        val scrollState = rememberScrollState()
                        val nestedScrollInterop = rememberNestedScrollInteropConnection()
                        LaunchedEffect(scrollState.canScrollBackward) {
                            dialog.behavior.isDraggable = !scrollState.canScrollBackward
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .nestedScroll(nestedScrollInterop)
                                .verticalScroll(scrollState)
                                .navigationBarsPadding()
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                        Column {
                            Text(
                                text = context.getString(R.string.audio_track),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = when {
                                    totalCount == 0 -> "No audio tracks detected in this media"
                                    totalCount == 1 -> "Single audio track available"
                                    else -> "$totalCount audio tracks available"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }

                        if (totalCount == 0) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "This media stream has no selectable audio tracks.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        } else if (useYouTubeDubs) {
                            val activeId = pbState.activeAudioTrackId
                            ytAudioTracks.forEach { ytTrack ->
                                val selected = if (activeId != null) {
                                    ytTrack.formatId == activeId
                                } else {
                                    ytTrack.isDefault
                                }
                                val chText = when (ytTrack.channels) {
                                    1 -> "Mono"
                                    2 -> "Stereo"
                                    6 -> "5.1"
                                    else -> if (ytTrack.channels > 0) "${ytTrack.channels} ch" else null
                                }
                                val brText = if (ytTrack.bitrateKbps > 0) "${ytTrack.bitrateKbps} kbps" else null
                                val spec = listOfNotNull(chText, brText, ytTrack.codec).joinToString(" · ")
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                                    contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                    border = BorderStroke(
                                        width = if (selected) 1.4.dp else 1.dp,
                                        color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable(enabled = !selected) {
                                            HapticUtil.performTabSelect(context, view)
                                            com.deniscerri.ytdl.playback.PlaybackController.switchAudioTrack(ytTrack)
                                            onSelectionChanged()
                                            dialog.dismiss()
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 13.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_language),
                                            contentDescription = null,
                                            tint = if (selected) cs.primary else cs.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = ytTrack.label,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (spec.isNotBlank()) {
                                                Text(
                                                    text = spec,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (selected) {
                                                        cs.onPrimaryContainer.copy(alpha = 0.80f)
                                                    } else {
                                                        cs.onSurfaceVariant
                                                    },
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        if (selected) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(cs.primary)
                                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                            ) {
                                                Text(
                                                    text = "Active",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onPrimary,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            tracks.forEach { opt ->
                                val selected = opt.isSelected
                                val clickable = !singleTrackOnly && opt.isSupported
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                                    contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                    border = BorderStroke(
                                        width = if (selected) 1.4.dp else 1.dp,
                                        color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .alpha(if (opt.isSupported) 1f else 0.5f)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable(enabled = clickable) {
                                            onUserInteraction?.invoke()
                                            HapticUtil.performTabSelect(context, view)
                                            if (controller.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
                                                val builder = controller.trackSelectionParameters.buildUpon()
                                                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                                    .setOverrideForType(
                                                        TrackSelectionOverride(opt.group.mediaTrackGroup, opt.trackIndex)
                                                    )
                                                val lang = opt.group.getTrackFormat(opt.trackIndex).language
                                                if (!lang.isNullOrBlank() && !lang.equals("und", ignoreCase = true)) {
                                                    builder.setPreferredAudioLanguage(lang)
                                                }
                                                controller.trackSelectionParameters = builder.build()
                                            }
                                            onSelectionChanged()
                                            dialog.dismiss()
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 13.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_language),
                                            contentDescription = null,
                                            tint = if (selected) cs.primary else cs.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = opt.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (opt.subtitle.isNotBlank()) {
                                                Text(
                                                    text = opt.subtitle,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (selected) {
                                                        cs.onPrimaryContainer.copy(alpha = 0.80f)
                                                    } else {
                                                        cs.onSurfaceVariant
                                                    },
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        if (selected) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(cs.primary)
                                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                            ) {
                                                Text(
                                                    text = "Active",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onPrimary,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = { dialog.dismiss() }) {
                                Text(context.getString(R.string.ok))
                            }
                        }
                    }
                    }
                }
            }
        }
        dialog.setContentView(composeView)
        dialog.applyTransparentSheetBackground()
        onDialogCreated?.invoke(dialog)
        onDialogVisibilityChange?.invoke(true)
        dialog.setOnDismissListener { onDialogVisibilityChange?.invoke(false) }
        dialog.show()
    }

    @androidx.compose.runtime.Composable
    private fun CaptionStylePickerSection(
        prefs: SharedPreferences,
        isVaultSession: Boolean = false,
        onStyleUpdated: () -> Unit,
    ) {
        val context = androidx.compose.ui.platform.LocalContext.current
        val view = androidx.compose.ui.platform.LocalView.current
        val cs = MaterialTheme.colorScheme
        var version by remember { mutableIntStateOf(0) }
        @Suppress("UNUSED_EXPRESSION")
        version
        val resolved = resolveCaptionStyle(prefs, isVaultSession = isVaultSession)

        fun updateVaultStyle(transform: (ResolvedCaptionStyle) -> ResolvedCaptionStyle) {
            val base = vaultSessionCaptionStyle ?: resolveCaptionStyle(prefs, isVaultSession = true)
            vaultSessionCaptionStyle = transform(base)
            version++
            onStyleUpdated()
        }

        fun updatePref(
            vaultTransform: (ResolvedCaptionStyle) -> ResolvedCaptionStyle,
            block: SharedPreferences.Editor.() -> Unit,
        ) {
            if (isVaultSession) {
                updateVaultStyle(vaultTransform)
            } else {
                prefs.edit().apply(block).apply()
                version++
                onStyleUpdated()
            }
        }

        fun rebuildCustomStyle(
            cur: ResolvedCaptionStyle,
            fg: Int = cur.fgColor,
            bgBase: Int = cur.bgBaseRgb,
            opacity: Int = cur.bgOpacityPercent,
            edge: Int = cur.edgeType,
        ): ResolvedCaptionStyle {
            val alphaByte = (opacity.coerceIn(0, 100) * 255f / 100f).roundToInt().coerceIn(0, 255)
            val bgWithAlpha = Color.argb(alphaByte, Color.red(bgBase), Color.green(bgBase), Color.blue(bgBase))
            val edgeColor = if (edge == CaptionStyleCompat.EDGE_TYPE_NONE) {
                Color.TRANSPARENT
            } else if (ColorUtils.calculateLuminance(fg) < 0.25) {
                Color.WHITE
            } else {
                Color.BLACK
            }
            return cur.copy(
                preset = CaptionStylePreset.CUSTOM,
                fgColor = fg,
                bgColorWithAlpha = bgWithAlpha,
                bgBaseRgb = bgBase,
                bgOpacityPercent = opacity.coerceIn(0, 100),
                edgeType = edge,
                edgeColor = edgeColor,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = context.getString(R.string.subtitles_style_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )

            // Live caption preview banner
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = ComposeColor(0xFF0E1117),
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val previewShadow = when (resolved.edgeType) {
                        CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        CaptionStyleCompat.EDGE_TYPE_RAISED -> Shadow(
                            color = ComposeColor(resolved.edgeColor).copy(alpha = 0.9f),
                            blurRadius = if (resolved.edgeType == CaptionStyleCompat.EDGE_TYPE_OUTLINE) 4f else 6f,
                        )
                        else -> null
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(ComposeColor(resolved.bgColorWithAlpha))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "Captions will look like this · Aa",
                            style = TextStyle(
                                color = ComposeColor(resolved.fgColor),
                                fontSize = (15f * resolved.fontScale).coerceIn(11f, 26f).sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                shadow = previewShadow,
                            ),
                        )
                    }
                }
            }

            // 6-card "Aa" Preset grid (2 rows x 3 columns)
            val presets = CaptionStylePreset.entries
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.chunked(3).forEach { rowPresets ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowPresets.forEach { presetOpt ->
                            val selected = resolved.preset == presetOpt
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                                border = BorderStroke(
                                    width = if (selected) 1.6.dp else 1.dp,
                                    color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        updatePref(
                                            vaultTransform = { cur ->
                                                if (presetOpt == CaptionStylePreset.CUSTOM) {
                                                    rebuildCustomStyle(cur)
                                                } else {
                                                    val opacityPct = (Color.alpha(presetOpt.bgColorArgb) * 100f / 255f)
                                                        .roundToInt().coerceIn(0, 100)
                                                    cur.copy(
                                                        preset = presetOpt,
                                                        fgColor = presetOpt.fgColor,
                                                        bgColorWithAlpha = presetOpt.bgColorArgb,
                                                        bgBaseRgb = Color.rgb(
                                                            Color.red(presetOpt.bgColorArgb),
                                                            Color.green(presetOpt.bgColorArgb),
                                                            Color.blue(presetOpt.bgColorArgb),
                                                        ),
                                                        bgOpacityPercent = opacityPct,
                                                        edgeType = presetOpt.edgeType,
                                                        edgeColor = presetOpt.edgeColor,
                                                    )
                                                }
                                            },
                                        ) {
                                            putString(PREF_CAPTION_PRESET, presetOpt.name)
                                        }
                                    },
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(34.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(ComposeColor(presetOpt.bgColorArgb))
                                            .border(
                                                0.8.dp,
                                                ComposeColor.White.copy(alpha = 0.18f),
                                                RoundedCornerShape(9.dp),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "Aa",
                                            color = ComposeColor(presetOpt.fgColor),
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    Text(
                                        text = presetOpt.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Expandable Custom caption style panel
            AnimatedVisibility(visible = resolved.preset == CaptionStylePreset.CUSTOM) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Custom caption style",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )

                        val textSwatches = listOf(
                            Color.WHITE,
                            Color.YELLOW,
                            Color.CYAN,
                            Color.rgb(120, 255, 160),
                            Color.rgb(255, 130, 175),
                            Color.rgb(255, 175, 80),
                            Color.BLACK,
                        )
                        Text("Text color", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            textSwatches.forEach { argb ->
                                val isPicked = (argb and 0xFFFFFF) == (resolved.fgColor and 0xFFFFFF)
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(ComposeColor(argb))
                                        .border(
                                            width = if (isPicked) 2.5.dp else 1.dp,
                                            color = if (isPicked) cs.primary else cs.outlineVariant,
                                            shape = CircleShape,
                                        )
                                        .clickable {
                                            HapticUtil.performToggle(context, view)
                                            updatePref(vaultTransform = { cur -> rebuildCustomStyle(cur, fg = argb) }) {
                                                putString(PREF_CAPTION_PRESET, CaptionStylePreset.CUSTOM.name)
                                                putInt(PREF_CAPTION_TEXT_COLOR, argb)
                                            }
                                        },
                                )
                            }
                        }

                        val bgSwatches = listOf(
                            Color.BLACK,
                            Color.rgb(24, 28, 36),
                            Color.rgb(0, 32, 128),
                            Color.rgb(92, 16, 48),
                            Color.WHITE,
                        )
                        Text("Background color", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            bgSwatches.forEach { argb ->
                                val isPicked = (argb and 0xFFFFFF) == (resolved.bgBaseRgb and 0xFFFFFF)
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(ComposeColor(argb))
                                        .border(
                                            width = if (isPicked) 2.5.dp else 1.dp,
                                            color = if (isPicked) cs.primary else cs.outlineVariant,
                                            shape = CircleShape,
                                        )
                                        .clickable {
                                            HapticUtil.performToggle(context, view)
                                            updatePref(vaultTransform = { cur -> rebuildCustomStyle(cur, bgBase = argb) }) {
                                                putString(PREF_CAPTION_PRESET, CaptionStylePreset.CUSTOM.name)
                                                putInt(PREF_CAPTION_BG_COLOR, argb)
                                            }
                                        },
                                )
                            }
                        }

                        Column {
                            Text(
                                text = "Background opacity: ${resolved.bgOpacityPercent}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            @Suppress("DEPRECATION")
                            Slider(
                                value = resolved.bgOpacityPercent.toFloat(),
                                onValueChange = { v ->
                                    val snapped = ((v / 5f).roundToInt() * 5).coerceIn(0, 100)
                                    updatePref(vaultTransform = { cur -> rebuildCustomStyle(cur, opacity = snapped) }) {
                                        putString(PREF_CAPTION_PRESET, CaptionStylePreset.CUSTOM.name)
                                        putInt(PREF_CAPTION_BG_OPACITY, snapped)
                                    }
                                },
                                valueRange = 0f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = cs.primary,
                                    activeTrackColor = cs.primary,
                                ),
                            )
                        }

                        val edgeOptions = listOf(
                            CaptionStyleCompat.EDGE_TYPE_NONE to "None",
                            CaptionStyleCompat.EDGE_TYPE_OUTLINE to "Outline",
                            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW to "Shadow",
                            CaptionStyleCompat.EDGE_TYPE_RAISED to "Raised",
                        )
                        Text("Edge style", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            edgeOptions.forEach { (edgeVal, label) ->
                                val isPicked = resolved.edgeType == edgeVal
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isPicked) cs.primaryContainer else cs.surfaceContainer,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isPicked) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            HapticUtil.performTabSelect(context, view)
                                            updatePref(vaultTransform = { cur -> rebuildCustomStyle(cur, edge = edgeVal) }) {
                                                putString(PREF_CAPTION_PRESET, CaptionStylePreset.CUSTOM.name)
                                                putInt(PREF_CAPTION_EDGE_TYPE, edgeVal)
                                            }
                                        },
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (isPicked) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isPicked) cs.onPrimaryContainer else cs.onSurface,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Font size scale selector
            val scaleOptions = listOf(
                0.75f to "75%",
                1.00f to "100%",
                1.25f to "125%",
                1.50f to "150%",
                2.00f to "200%",
            )
            Text(
                text = context.getString(R.string.subtitles_size_label),
                style = MaterialTheme.typography.labelLarge,
                color = cs.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                scaleOptions.forEach { (scaleVal, label) ->
                    val isPicked = kotlin.math.abs(resolved.fontScale - scaleVal) < 0.08f
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isPicked) cs.primaryContainer else cs.surfaceContainerHigh,
                        border = BorderStroke(
                            1.dp,
                            if (isPicked) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                updatePref(vaultTransform = { cur -> cur.copy(fontScale = scaleVal) }) {
                                    putFloat(PREF_CAPTION_FONT_SCALE, scaleVal)
                                }
                            },
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isPicked) FontWeight.Bold else FontWeight.Medium,
                                color = if (isPicked) cs.onPrimaryContainer else cs.onSurface,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = context.getString(R.string.subtitles_apply_embedded_styles),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                YtdlSwitch(
                    checked = resolved.applyEmbeddedStyles,
                    onCheckedChange = { enabled ->
                        updatePref(vaultTransform = { cur -> cur.copy(applyEmbeddedStyles = enabled) }) {
                            putBoolean(PREF_SUB_EMBEDDED_STYLES, enabled)
                        }
                    },
                )
            }
        }
    }

    /**
     * Unified Player Settings bottom sheet consolidating Playback Speed, Screen Fit / Resize,
     * Audio Track, Subtitles, Background Play, and SponsorBlock cleanly behind one gear button.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun showPlayerSettingsSheet(
        context: Context,
        player: Player?,
        playerView: PlayerView,
        subtitleViewOverride: SubtitleView? = null,
        currentResizeMode: Int,
        allowZoomFill: Boolean = true,
        backgroundPlayEnabled: Boolean,
        onSpeedSelected: (Float) -> Unit,
        onResizeModeSelected: (Int) -> Unit,
        onBackgroundPlayToggled: (Boolean) -> Unit,
        onOpenSponsorBlock: () -> Unit,
        onImportSubtitle: (() -> Unit)? = null,
        onOpenInfo: (() -> Unit)? = null,
        onOpenEqualizer: (() -> Unit)? = null,
        equalizerSummary: String? = null,
        onSubtitlesOrAudioChanged: () -> Unit = {},
        showBackgroundPlay: Boolean = true,
        showSponsorBlock: Boolean = true,
        useGlobalPlaybackState: Boolean = true,
        secureWindow: Boolean = false,
        isVaultSession: Boolean = false,
        onSubtitlePreferenceChanged: ((enabled: Boolean, lang: String?) -> Unit)? = null,
        onDialogVisibilityChange: ((Boolean) -> Unit)? = null,
        onDialogCreated: ((BottomSheetDialog) -> Unit)? = null,
        onUserInteraction: (() -> Unit)? = null,
    ) {
        val dialog = BottomSheetDialog(context)
        if (isVaultSession || secureWindow) {
            com.deniscerri.ytdl.vault.VaultRuntimeGuard.hardenWindow(
                dialog.window,
                protectScreenshots = secureWindow
            )
        }
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        val initialSpeed = player?.playbackParameters?.speed ?: 1.0f

        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                YtdlnisTheme {
                    com.deniscerri.ytdl.ui.compose.play.PlayerM3BottomSheetContainer {
                        val cs = MaterialTheme.colorScheme
                        val view = androidx.compose.ui.platform.LocalView.current
                        var selectedSpeed by remember { androidx.compose.runtime.mutableFloatStateOf(initialSpeed) }
                        var selectedResize by remember { mutableIntStateOf(currentResizeMode) }
                        var bgEnabled by remember { mutableStateOf(backgroundPlayEnabled) }

                        val audioSummary = remember(player, useGlobalPlaybackState) {
                            getActiveAudioTrackLabel(player, useGlobalPlaybackState)
                        }
                        val subtitleSummary = remember(player) { getActiveSubtitleLabel(player, context) }
                        val sponsorEnabled = remember(context) { SponsorBlockPrefs.isPlayerEnabled(context) }
                        val scrollState = rememberScrollState()
                        val nestedScrollInterop = rememberNestedScrollInteropConnection()
                        LaunchedEffect(scrollState.canScrollBackward) {
                            dialog.behavior.isDraggable = !scrollState.canScrollBackward
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .nestedScroll(nestedScrollInterop)
                                .verticalScroll(scrollState)
                                .navigationBarsPadding()
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                        Text(
                            text = context.getString(R.string.settings),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )

                        // Quick Playback Speed pills
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Playback speed",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = if (selectedSpeed % 1f == 0f) "${selectedSpeed.toInt()}x" else "${selectedSpeed}x",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.primary,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                val speedChoices = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    speedChoices.forEach { spd ->
                                        val isSelected = kotlin.math.abs(selectedSpeed - spd) < 0.04f
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isSelected) cs.primaryContainer else cs.surfaceContainer,
                                            border = BorderStroke(
                                                1.dp,
                                                if (isSelected) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable {
                                                    onUserInteraction?.invoke()
                                                    HapticUtil.performTabSelect(context, view)
                                                    selectedSpeed = spd
                                                    onSpeedSelected(spd)
                                                },
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(vertical = 8.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = if (spd % 1f == 0f) "${spd.toInt()}x" else "${spd}x",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSelected) cs.onPrimaryContainer else cs.onSurface,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Screen fit / Resize mode chips
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = context.getString(R.string.resize_mode),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    if (!allowZoomFill) {
                                        Text(
                                            text = "Fit locked in portrait",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                }
                                val resizeChoices = listOf(
                                    AspectRatioFrameLayout.RESIZE_MODE_FIT to context.getString(R.string.resize_fit),
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM to context.getString(R.string.resize_zoom),
                                    AspectRatioFrameLayout.RESIZE_MODE_FILL to context.getString(R.string.resize_fill),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    resizeChoices.forEach { (mode, label) ->
                                        val isAllowed = allowZoomFill || mode == AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        val isSelected = selectedResize == mode
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (isSelected) cs.primaryContainer else cs.surfaceContainer,
                                            border = BorderStroke(
                                                1.dp,
                                                if (isSelected) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .alpha(if (isAllowed) 1f else 0.45f)
                                                .clip(RoundedCornerShape(12.dp))
                                                .clickable {
                                                    onUserInteraction?.invoke()
                                                    HapticUtil.performTabSelect(context, view)
                                                    if (isAllowed) selectedResize = mode
                                                    onResizeModeSelected(mode)
                                                },
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(vertical = 9.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = label,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSelected) cs.onPrimaryContainer else cs.onSurface,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Action rows for Audio track, Subtitles, SponsorBlock, Background play
                        @androidx.compose.runtime.Composable
                        fun SettingsNavRow(
                            iconRes: Int,
                            title: String,
                            valueText: String,
                            onClick: () -> Unit,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        onClick()
                                    },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(iconRes),
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = valueText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Icon(
                                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                                        contentDescription = null,
                                        tint = cs.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        SettingsNavRow(
                            iconRes = R.drawable.ic_language,
                            title = context.getString(R.string.audio_track),
                            valueText = audioSummary,
                        ) {
                            onUserInteraction?.invoke()
                            // Open child sheet BEFORE dismissing parent so Vault's internalOverlayCount
                            // stays > 0 across the transition and never triggers a blackout pause flicker.
                            showAudioTrackSheet(
                                context = context,
                                player = player,
                                useGlobalPlaybackState = useGlobalPlaybackState,
                                secureWindow = secureWindow,
                                isVaultSession = isVaultSession,
                                onDialogVisibilityChange = onDialogVisibilityChange,
                                onDialogCreated = onDialogCreated,
                                onUserInteraction = onUserInteraction,
                                onSelectionChanged = onSubtitlesOrAudioChanged,
                            )
                            dialog.dismiss()
                        }

                        SettingsNavRow(
                            iconRes = R.drawable.ic_subtitles,
                            title = context.getString(R.string.subtitles),
                            valueText = subtitleSummary,
                        ) {
                            onUserInteraction?.invoke()
                            showSubtitlesSheet(
                                context = context,
                                player = player,
                                playerView = playerView,
                                subtitleViewOverride = subtitleViewOverride,
                                onImportSubtitle = onImportSubtitle,
                                secureWindow = secureWindow,
                                isVaultSession = isVaultSession,
                                onSubtitlePreferenceChanged = onSubtitlePreferenceChanged,
                                onDialogVisibilityChange = onDialogVisibilityChange,
                                onDialogCreated = onDialogCreated,
                                onUserInteraction = onUserInteraction,
                                onSelectionChanged = onSubtitlesOrAudioChanged,
                            )
                            dialog.dismiss()
                        }

                        if (onOpenEqualizer != null) {
                            SettingsNavRow(
                                iconRes = R.drawable.ic_equalizer,
                                title = "Equalizer",
                                valueText = equalizerSummary ?: "Off",
                            ) {
                                onUserInteraction?.invoke()
                                onOpenEqualizer()
                                dialog.dismiss()
                            }
                        }

                        if (showSponsorBlock) {
                            SettingsNavRow(
                                iconRes = R.drawable.ic_sponsorblock,
                                title = context.getString(R.string.sponsorblock),
                                valueText = if (sponsorEnabled) "On" else "Off",
                            ) {
                                onOpenSponsorBlock()
                                dialog.dismiss()
                            }
                        }

                        if (onOpenInfo != null) {
                            SettingsNavRow(
                                iconRes = R.drawable.ic_info,
                                title = context.getString(R.string.info),
                                valueText = "Details",
                            ) {
                                onUserInteraction?.invoke()
                                // Open info sheet BEFORE dismissing parent so Vault's
                                // internalOverlayCount stays > 0 without a blackout flicker.
                                onOpenInfo()
                                dialog.dismiss()
                            }
                        }

                        if (showBackgroundPlay) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_headphones),
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = context.getString(R.string.background_play),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "Keep playing audio when exiting video",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                    YtdlSwitch(
                                        checked = bgEnabled,
                                        onCheckedChange = { checked ->
                                            bgEnabled = checked
                                            onBackgroundPlayToggled(checked)
                                        },
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = { dialog.dismiss() }) {
                                Text(context.getString(R.string.ok))
                            }
                        }
                    }
                    }
                }
            }
        }
        dialog.setContentView(composeView)
        dialog.applyTransparentSheetBackground()
        onDialogCreated?.invoke(dialog)
        onDialogVisibilityChange?.invoke(true)
        dialog.setOnDismissListener { onDialogVisibilityChange?.invoke(false) }
        dialog.show()
    }

    private fun BottomSheetDialog.applyTransparentSheetBackground() {
        setOnShowListener {
            findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                sheet.setBackgroundColor(Color.TRANSPARENT)
                BottomSheetBehavior.from(sheet).apply {
                    skipCollapsed = true
                    state = BottomSheetBehavior.STATE_EXPANDED
                }
            }
        }
    }

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }
}
