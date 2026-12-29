package com.deniscerri.ytdl.playback.chapters

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import java.util.Locale

enum class SponsorBlockActionMode(val label: String) {
    AUTO_SKIP("Auto-Skip"),
    AUTO_FADE_10S("10s Fade"),
    SHOW_SKIP_BUTTON("Show Skip Button"),
    OFF("Off");

    companion object {
        fun fromStored(raw: String?, fallback: SponsorBlockActionMode): SponsorBlockActionMode {
            if (raw.isNullOrBlank()) return fallback
            return entries.firstOrNull { it.name == raw } ?: fallback
        }
    }
}

/**
 * ReVanced Extended / SponsorBlock categories parsed from `[SponsorBlock]: ...` chapter tags.
 */
enum class SponsorBlockCategory(
    val id: String,
    val displayName: String,
    val colorArgb: Int,
    val buttonLabel: String,
    val defaultAction: SponsorBlockActionMode,
    val isJumpOnly: Boolean = false,
) {
    SPONSOR(
        id = "sponsor",
        displayName = "Sponsor",
        colorArgb = 0xFF00D400.toInt(),
        buttonLabel = "Skip sponsor",
        defaultAction = SponsorBlockActionMode.AUTO_SKIP,
    ),
    SELFPROMO(
        id = "selfpromo",
        displayName = "Unpaid/Self Promotion",
        colorArgb = 0xFFFFFF00.toInt(),
        buttonLabel = "Skip self-promo",
        defaultAction = SponsorBlockActionMode.AUTO_SKIP,
    ),
    INTERACTION(
        id = "interaction",
        displayName = "Interaction Reminder",
        colorArgb = 0xFFCC00FF.toInt(),
        buttonLabel = "Skip reminder",
        defaultAction = SponsorBlockActionMode.SHOW_SKIP_BUTTON,
    ),
    INTRO(
        id = "intro",
        displayName = "Intermission/Intro Animation",
        colorArgb = 0xFF00FFFF.toInt(),
        buttonLabel = "Skip intro",
        defaultAction = SponsorBlockActionMode.SHOW_SKIP_BUTTON,
    ),
    OUTRO(
        id = "outro",
        displayName = "Endcards/Credits",
        colorArgb = 0xFF0202ED.toInt(),
        buttonLabel = "Skip outro",
        defaultAction = SponsorBlockActionMode.SHOW_SKIP_BUTTON,
    ),
    PREVIEW(
        id = "preview",
        displayName = "Preview/Recap",
        colorArgb = 0xFF008FD6.toInt(),
        buttonLabel = "Skip preview",
        defaultAction = SponsorBlockActionMode.SHOW_SKIP_BUTTON,
    ),
    FILLER(
        id = "filler",
        displayName = "Filler Tangent/Jokes",
        colorArgb = 0xFF7300FF.toInt(),
        buttonLabel = "Skip filler",
        defaultAction = SponsorBlockActionMode.SHOW_SKIP_BUTTON,
    ),
    MUSIC_OFFTOPIC(
        id = "music_offtopic",
        displayName = "Non-Music Section",
        colorArgb = 0xFFFF9900.toInt(),
        buttonLabel = "Skip non-music",
        defaultAction = SponsorBlockActionMode.SHOW_SKIP_BUTTON,
    ),
    POI_HIGHLIGHT(
        id = "poi_highlight",
        displayName = "Highlight",
        colorArgb = 0xFFFF1684.toInt(),
        buttonLabel = "Jump to highlight",
        defaultAction = SponsorBlockActionMode.AUTO_FADE_10S,
        isJumpOnly = true,
    );

    companion object {
        private const val SPONSORBLOCK_PREFIX = "[SponsorBlock]:"

        fun fromId(rawId: String?): SponsorBlockCategory? {
            if (rawId.isNullOrBlank()) return null
            val clean = rawId.trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { it.id == clean || it.name.lowercase(Locale.ROOT) == clean }
        }

        /**
         * Parses an embedded chapter title starting with `[SponsorBlock]:` (case-insensitive).
         * Regular chapters without that prefix return `null` so normal chapters remain navigable.
         */
        fun fromChapterTitle(title: String?): SponsorBlockCategory? {
            val trimmed = title?.trim() ?: return null
            if (!trimmed.startsWith(SPONSORBLOCK_PREFIX, ignoreCase = true)) return null
            val afterPrefix = trimmed.substring(SPONSORBLOCK_PREFIX.length).trim()
            if (afterPrefix.isEmpty()) return null

            val normalized = afterPrefix.lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9_]+"), " ")
                .trim()

            return when {
                normalized == "poi_highlight" || normalized.contains("highlight") -> POI_HIGHLIGHT
                normalized == "music_offtopic" ||
                    normalized.contains("non music") ||
                    normalized.contains("nonmusic") ||
                    normalized.contains("offtopic") ||
                    normalized.contains("off topic") -> MUSIC_OFFTOPIC
                normalized == "selfpromo" ||
                    normalized.contains("self promo") ||
                    normalized.contains("self promotion") ||
                    normalized.contains("selfpromotion") ||
                    normalized.contains("unpaid") -> SELFPROMO
                normalized == "interaction" ||
                    normalized.contains("interaction") ||
                    normalized.contains("reminder") ||
                    normalized.contains("subscribe") -> INTERACTION
                normalized == "intro" ||
                    normalized.contains("intro") ||
                    normalized.contains("intermission") -> INTRO
                normalized == "outro" ||
                    normalized.contains("outro") ||
                    normalized.contains("endcard") ||
                    normalized.contains("end card") ||
                    normalized.contains("credit") -> OUTRO
                normalized == "preview" ||
                    normalized.contains("preview") ||
                    normalized.contains("recap") ||
                    normalized.contains("hook") -> PREVIEW
                normalized == "filler" ||
                    normalized.contains("filler") ||
                    normalized.contains("tangent") ||
                    normalized.contains("joke") -> FILLER
                normalized == "sponsor" ||
                    normalized.contains("sponsor") ||
                    normalized.contains("paid promotion") -> SPONSOR
                else -> null
            }
        }

        /** Removes a leading `[SponsorBlock]:` tag cleanly if present, returning a clean display name. */
        fun cleanChapterTitle(title: String): String {
            fromChapterTitle(title)?.let { return it.displayName }
            val trimmed = title.trim()
            return if (trimmed.startsWith(SPONSORBLOCK_PREFIX, ignoreCase = true)) {
                trimmed.substring(SPONSORBLOCK_PREFIX.length).trim().ifEmpty { trimmed }
            } else {
                trimmed
            }
        }
    }
}

/** Per-category and master SponsorBlock playback preferences stored in default SharedPreferences. */
object SponsorBlockPrefs {
    private const val PREF_PLAYER_ENABLED = "player_sponsorblock_enabled"
    private const val LEGACY_USE_SPONSORBLOCK = "use_sponsorblock"
    private const val KEY_ACTION_PREFIX = "sponsorblock_player_mode_"

    private fun prefs(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    fun isPlayerEnabled(context: Context): Boolean {
        val sp = prefs(context)
        return if (sp.contains(PREF_PLAYER_ENABLED)) {
            sp.getBoolean(PREF_PLAYER_ENABLED, true)
        } else {
            sp.getBoolean(LEGACY_USE_SPONSORBLOCK, true)
        }
    }

    fun setPlayerEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(PREF_PLAYER_ENABLED, enabled).apply()
    }

    /** Raw configured action mode for [category] regardless of master switch. */
    fun getConfiguredAction(context: Context, category: SponsorBlockCategory): SponsorBlockActionMode {
        val raw = prefs(context).getString(KEY_ACTION_PREFIX + category.id, null)
        val parsed = SponsorBlockActionMode.fromStored(raw, category.defaultAction)
        return when {
            category.isJumpOnly && parsed == SponsorBlockActionMode.AUTO_SKIP -> SponsorBlockActionMode.AUTO_FADE_10S
            !category.isJumpOnly && parsed == SponsorBlockActionMode.AUTO_FADE_10S -> SponsorBlockActionMode.SHOW_SKIP_BUTTON
            else -> parsed
        }
    }

    /** Effective runtime action mode for [category] (returns [SponsorBlockActionMode.OFF] when player SponsorBlock is disabled). */
    fun getAction(context: Context, category: SponsorBlockCategory): SponsorBlockActionMode {
        if (!isPlayerEnabled(context)) return SponsorBlockActionMode.OFF
        return getConfiguredAction(context, category)
    }

    fun setAction(context: Context, category: SponsorBlockCategory, mode: SponsorBlockActionMode) {
        val safeMode = when {
            category.isJumpOnly && mode == SponsorBlockActionMode.AUTO_SKIP -> SponsorBlockActionMode.AUTO_FADE_10S
            !category.isJumpOnly && mode == SponsorBlockActionMode.AUTO_FADE_10S -> SponsorBlockActionMode.SHOW_SKIP_BUTTON
            else -> mode
        }
        prefs(context).edit().putString(KEY_ACTION_PREFIX + category.id, safeMode.name).apply()
    }

    fun resetAll(context: Context) {
        val editor = prefs(context).edit().remove(PREF_PLAYER_ENABLED)
        SponsorBlockCategory.entries.forEach { cat ->
            editor.remove(KEY_ACTION_PREFIX + cat.id)
        }
        editor.apply()
    }
}
