package com.deniscerri.ytdl.search

import java.util.Locale

/**
 * Compact offline mood, vibe & multilingual (English + Romanized Hindi/Urdu/Punjabi)
 * query expander. Bridges natural intent queries like "Arijit romantic song", "sad heartbreak",
 * or "chill lofi" directly to yt-dlp tags and Romanized/plain lyrics without needing a
 * heavyweight multilingual transformer.
 */
object MoodExpander {

    data class ParsedQuery(
        val rawQuery: String,
        val normalizedTokens: List<String>,
        /** Entity / artist / title / topic terms that should match tightly. */
        val strictTokens: List<String>,
        /** Mood trigger expansions derived from any mood keywords in the query. */
        val moodTriggerTerms: Set<String>,
        /** Original mood keywords matched in the query. */
        val detectedMoods: Set<String>,
    )

    private val FILLER_WORDS = setOf(
        "song", "songs", "track", "tracks", "music", "audio", "video", "videos",
        "gaana", "gana", "gaane", "clip", "clips", "file", "files", "my", "the",
        "a", "an", "of", "for", "me", "in", "on", "to", "with", "best", "top",
    )

    private val MOOD_GROUPS: Map<Set<String>, List<String>> = linkedMapOf(
        setOf("romantic", "romance", "love", "lovestory", "pyaar", "pyar", "ishq", "mohabbat", "crush", "valentine") to listOf(
            "romantic", "romance", "love", "pyaar", "pyar", "ishq", "mohabbat", "dil",
            "sanam", "jaana", "jaanu", "mehboob", "humsafar", "sajna", "saathiya",
            "melody", "soulful", "heart", "sweetheart", "darling", "baby", "forever",
            "bollywood love", "love song", "chahat", "deewana", "deewani", "naina", "ranjheya",
        ),
        setOf("sad", "heartbreak", "broken", "crying", "cry", "depressed", "lonely", "alone", "dard", "bewafa", "breakup", "emotional") to listOf(
            "sad", "heartbreak", "breakup", "dard", "aansu", "ansu", "tanha", "tanhaai",
            "judaai", "judai", "bewafa", "cry", "tears", "alone", "broken", "alvida",
            "khamoshi", "gham", "yaad", "yaadein", "adhura", "zakhmi", "roya", "rona",
            "emotional", "pain", "hurt", "miss", "missing", "goodbye", "lonely",
        ),
        setOf("chill", "lofi", "calm", "relax", "relaxing", "peaceful", "sleep", "night", "slow", "reverb", "study", "soft") to listOf(
            "lofi", "lo-fi", "chill", "slowed", "reverb", "acoustic", "unplugged", "calm",
            "relax", "soft", "peaceful", "ambient", "sleep", "night", "midnight", "rain",
            "sukoon", "sukun", "gentle", "mellow", "soothing", "instrumental",
        ),
        setOf("party", "dance", "club", "dj", "workout", "gym", "hype", "energetic", "pump", "bhangra", "upbeat", "bass") to listOf(
            "party", "dance", "dj", "remix", "bass", "club", "nach", "naach", "bhangra",
            "upbeat", "workout", "gym", "hype", "energetic", "beat", "beats", "banger",
            "dhol", "bollywood dance", "edm", "trap", "phonk", "fast",
        ),
        setOf("sufi", "qawwali", "qawali", "spiritual", "devotional", "bhajan", "naat", "hamd", "soul") to listOf(
            "sufi", "qawwali", "qawali", "maula", "khuda", "allah", "rabba", "kun", "faya",
            "ishq", "ruhani", "devotional", "bhajan", "naat", "hamd", "spiritual", "nusrat",
            "rahat", "coke studio", "kalam",
        ),
        setOf("drive", "travel", "roadtrip", "road", "car", "highway", "journey", "vibe", "vibes") to listOf(
            "drive", "road", "trip", "travel", "safar", "highway", "car", "vibe", "vibes",
            "cruise", "long drive", "evening", "sunset", "breeze", "raaste",
        ),
        setOf("rap", "hiphop", "hip-hop", "desi", "punjabi", "drill", "gangster", "attitude") to listOf(
            "rap", "hiphop", "hip hop", "punjabi", "desi", "drill", "trap", "bars",
            "freestyle", "beat", "sidhu", "karan", "aujla", "ap dhillon", "divine", "raftaar",
        ),
        setOf("retro", "old", "classic", "90s", "80s", "nostalgia", "nostalgic", "evergreen", "golden") to listOf(
            "retro", "classic", "90s", "80s", "70s", "old", "evergreen", "nostalgia",
            "kishore", "rafi", "lata", "asha", "kumar sanu", "udit", "alka", "jagjit",
        ),
        setOf("funny", "comedy", "meme", "roast", "standup", "laugh") to listOf(
            "comedy", "funny", "meme", "roast", "standup", "stand-up", "parody", "skit", "humor",
        ),
        setOf("tech", "review", "unboxing", "coding", "programming", "tutorial", "guide", "ai") to listOf(
            "tech", "technology", "review", "unboxing", "smartphone", "laptop", "coding",
            "programming", "tutorial", "guide", "howto", "how to", "android", "ai", "gadget",
        ),
        setOf("gaming", "game", "gameplay", "esports", "walkthrough", "stream") to listOf(
            "gaming", "game", "gameplay", "walkthrough", "playthrough", "esports", "stream",
            "pubg", "bgmi", "valorant", "minecraft", "gta", "montage",
        ),
        setOf("podcast", "interview", "talk", "documentary", "explainer", "news", "history") to listOf(
            "podcast", "interview", "documentary", "explainer", "analysis", "deep dive",
            "episode", "story", "history", "politics", "science",
        ),
    )

    private val KEYWORD_TO_TRIGGERS: Map<String, List<String>> = buildMap {
        for ((keys, triggers) in MOOD_GROUPS) {
            for (k in keys) {
                put(k, triggers)
            }
        }
    }

    /** Stopwords ignored in Settings search unless the entire query consists of stopwords. */
    val SETTINGS_STOPWORDS: Set<String> = setOf(
        "a", "an", "the", "on", "in", "of", "to", "for", "my", "is", "it", "be", "at", "by",
        "or", "and", "as", "do", "if", "so", "up", "me", "we", "i", "how", "can", "get", "set",
        "use", "with", "from", "into", "this", "that", "turn", "make", "change", "enable",
        "disable", "show", "open", "want", "need", "settings", "setting", "option", "options",
        "app", "when", "while",
    )

    /** Multi-word natural intent phrases mapped to high-confidence Settings keywords. */
    val SETTINGS_PHRASE_SYNONYMS: Map<String, List<String>> = linkedMapOf(
        "dark mode" to listOf("dark mode", "amoled", "oled", "theme", "high contrast", "night mode"),
        "night mode" to listOf("dark mode", "amoled", "oled", "theme", "high contrast"),
        "black theme" to listOf("high contrast", "pure black", "amoled", "oled", "theme"),
        "light mode" to listOf("light mode", "theme", "appearance"),
        "always on display" to listOf("aod", "always on display", "lockscreen", "lyrics studio", "ambient"),
        "always on" to listOf("aod", "always on display", "lockscreen", "lyrics studio"),
        "lock screen" to listOf("aod", "lockscreen", "always on display", "lyrics studio"),
        "screen off" to listOf("aod", "always on display", "lockscreen", "screen off", "ambient"),
        "turn off screen" to listOf("aod", "always on display", "lockscreen", "screen off"),
        "save space" to listOf("temporary files", "cache", "cleanup", "free space", "file size", "storage"),
        "free space" to listOf("temporary files", "cache", "cleanup", "storage", "free space"),
        "clear cache" to listOf("temporary files", "cache", "cleanup", "ytdlp cache", "info jsons"),
        "low storage" to listOf("available storage", "temporary files", "cache", "storage"),
        "download folder" to listOf("video folder", "music folder", "download location", "directory", "path"),
        "save location" to listOf("video folder", "music folder", "download location", "directory", "path"),
        "download location" to listOf("video folder", "music folder", "download location", "directory", "path"),
        "skip ads" to listOf("sponsorblock", "skip ads", "sponsor"),
        "block ads" to listOf("sponsorblock", "skip ads", "sponsor"),
        "no ads" to listOf("sponsorblock", "skip ads", "sponsor"),
        "download speed" to listOf("concurrent", "aria2c", "limit rate", "bandwidth", "speed"),
        "faster download" to listOf("concurrent", "aria2c", "speed", "fragments"),
        "slow down" to listOf("limit rate", "throttle", "bandwidth", "download delay"),
        "audio quality" to listOf("audio bitrate", "audio codec", "audio format", "flac", "mp3", "opus"),
        "video quality" to listOf("video quality", "video codec", "video format", "4k", "1080p", "resolution"),
        "private vault" to listOf("private vault", "vault", "reset vault", "password", "pin"),
        "forgot password" to listOf("vault", "reset vault", "recovery phrase", "password"),
        "reset vault" to listOf("reset vault", "private vault", "wipe"),
        "mobile data" to listOf("metered", "cellular", "mobile data", "wifi"),
        "wifi only" to listOf("metered", "wifi", "cellular", "mobile data"),
        "battery optimization" to listOf("battery", "doze", "unrestricted", "background"),
        "floating lyrics" to listOf("floating overlay", "lyrics studio", "aod", "overlay"),
    )

    /** Curated offline single-word intent synonyms for Settings search (matched at word boundaries). */
    val SETTINGS_SYNONYMS: Map<String, List<String>> = mapOf(
        "dark" to listOf("dark mode", "theme", "amoled", "oled", "black", "high contrast"),
        "amoled" to listOf("oled", "pure black", "high contrast", "theme", "dark mode"),
        "oled" to listOf("amoled", "pure black", "high contrast", "theme", "dark mode"),
        "light" to listOf("light mode", "theme", "appearance"),
        "theme" to listOf("theme", "palette", "color", "amoled", "accent", "material", "dark mode"),
        "color" to listOf("palette", "accent", "material you", "theme", "lyrics text color"),
        "colors" to listOf("palette", "accent", "material you", "theme", "gradients"),
        "password" to listOf("vault", "reset vault", "pin", "recovery phrase", "private vault"),
        "pin" to listOf("vault", "password", "private vault", "reset vault"),
        "vault" to listOf("private vault", "reset vault", "wipe", "recovery phrase"),
        "hide" to listOf("incognito", "hide thumbnails", "fullscreen", "private", "secret"),
        "privacy" to listOf("incognito", "hide thumbnails", "vault", "private"),
        "secret" to listOf("vault", "incognito", "private"),
        "space" to listOf("cache", "temporary files", "storage", "cleanup", "file size"),
        "storage" to listOf("folder", "directory", "path", "cache", "temporary files", "available storage"),
        "cleanup" to listOf("temporary files", "cache", "leftover", "delete"),
        "location" to listOf("folder", "directory", "path", "download location"),
        "folder" to listOf("directory", "path", "music folder", "video folder", "cache folder"),
        "speed" to listOf("concurrent", "aria2c", "limit rate", "bandwidth", "fragments"),
        "throttle" to listOf("limit rate", "download delay", "bandwidth"),
        "ads" to listOf("sponsorblock", "skip ads", "sponsor"),
        "ad" to listOf("sponsorblock", "skip ads", "sponsor"),
        "lockscreen" to listOf("aod", "always on display", "lyrics studio", "ambient"),
        "aod" to listOf("always on display", "lockscreen", "lyrics studio", "visualizer", "ambient"),
        "visualizer" to listOf("visualizers", "lyrics studio", "spectrum", "wave", "aod"),
        "overlay" to listOf("floating overlay", "display over apps", "lyrics studio"),
        "font" to listOf("font", "typeface", "typography", "lyrics studio"),
        "cookie" to listOf("cookies", "login", "account", "sign in", "age"),
        "cookies" to listOf("cookies", "login", "account", "sign in"),
        "login" to listOf("cookies", "account", "sign in", "po token"),
        "bot" to listOf("po token", "potoken", "cookies", "player client"),
        "403" to listOf("player client", "po token", "cookies", "yt-dlp"),
        "subtitle" to listOf("subtitles", "captions", "subs", "language"),
        "subtitles" to listOf("subtitles", "captions", "subs", "srt", "vtt"),
        "caption" to listOf("subtitles", "captions", "subs"),
        "captions" to listOf("subtitles", "captions", "subs"),
        "backup" to listOf("backup", "export", "restore", "automatic backup"),
        "restore" to listOf("restore", "backup", "import"),
        "update" to listOf("update", "yt-dlp", "version", "changelog", "release"),
        "quality" to listOf("bitrate", "resolution", "codec", "format", "4k", "1080p"),
        "mp3" to listOf("audio format", "audio bitrate", "audio codec", "mp3"),
        "flac" to listOf("audio format", "audio codec", "flac"),
        "opus" to listOf("audio format", "audio codec", "opus"),
        "mp4" to listOf("video format", "compatible video", "video codec", "mp4"),
        "mkv" to listOf("video format", "mkv", "container"),
        "vibration" to listOf("haptic", "haptics", "feedback", "tactile"),
        "haptics" to listOf("vibration", "haptic", "feedback"),
        "battery" to listOf("battery", "doze", "unrestricted", "background"),
        "wifi" to listOf("metered", "cellular", "mobile data"),
        "schedule" to listOf("scheduler", "alarm", "schedule", "timer"),
        "timer" to listOf("scheduler", "alarm", "delay"),
    )

    fun parse(query: String): ParsedQuery {
        val normalized = tokenize(query)
        val strict = ArrayList<String>(normalized.size)
        val moods = LinkedHashSet<String>()
        val triggers = LinkedHashSet<String>()

        for (tok in normalized) {
            val moodList = KEYWORD_TO_TRIGGERS[tok]
            if (moodList != null) {
                moods.add(tok)
                triggers.addAll(moodList)
            } else if (tok !in FILLER_WORDS && tok.length >= 2) {
                strict.add(tok)
            }
        }

        // If user only typed filler words (e.g. "song"), fall back to raw tokens
        if (strict.isEmpty() && moods.isEmpty()) {
            strict.addAll(normalized)
        }

        return ParsedQuery(
            rawQuery = query.trim(),
            normalizedTokens = normalized,
            strictTokens = strict,
            moodTriggerTerms = triggers,
            detectedMoods = moods,
        )
    }

    fun tokenize(text: String): List<String> {
        val lower = text.lowercase(Locale.ROOT)
        val out = ArrayList<String>(8)
        val sb = StringBuilder(16)
        for (ch in lower) {
            if (ch.isLetterOrDigit() || ch == '\'') {
                sb.append(ch)
            } else if (sb.isNotEmpty()) {
                out.add(sb.toString())
                sb.setLength(0)
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }
}
