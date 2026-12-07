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

    /** Curated offline intent synonyms for Settings search (complements Model2Vec). */
    val SETTINGS_SYNONYMS: Map<String, List<String>> = mapOf(
        "dark" to listOf("theme", "amoled", "black", "appearance", "night", "color"),
        "light" to listOf("theme", "appearance", "color"),
        "theme" to listOf("appearance", "color", "amoled", "accent", "material", "dark"),
        "password" to listOf("vault", "pin", "lock", "security", "biometric", "private"),
        "pin" to listOf("vault", "password", "lock", "security", "private"),
        "hide" to listOf("vault", "incognito", "private", "secret"),
        "secret" to listOf("vault", "incognito", "private", "lock"),
        "space" to listOf("cache", "storage", "cleanup", "compress", "bitrate", "quality", "folder"),
        "storage" to listOf("folder", "directory", "path", "cache", "space", "sd"),
        "location" to listOf("folder", "directory", "path", "download"),
        "speed" to listOf("concurrent", "threads", "aria2", "limit", "bandwidth", "fast"),
        "slow" to listOf("limit", "aria2", "concurrent", "speed", "throttle"),
        "ads" to listOf("sponsorblock", "skip", "sponsor"),
        "ad" to listOf("sponsorblock", "skip", "sponsor"),
        "lockscreen" to listOf("aod", "always on", "lyrics", "notification"),
        "aod" to listOf("always on", "lock", "lyrics", "clock", "weather", "visualizer"),
        "font" to listOf("lyrics", "appearance", "style", "text", "size"),
        "cookie" to listOf("cookies", "login", "account", "sign in", "age"),
        "login" to listOf("cookies", "account", "sign in", "auth"),
        "subtitle" to listOf("subtitles", "captions", "subs", "language"),
        "caption" to listOf("subtitles", "captions", "subs"),
        "captions" to listOf("subtitles", "subs"),
        "backup" to listOf("export", "import", "restore", "json"),
        "restore" to listOf("backup", "import"),
        "update" to listOf("yt-dlp", "ytdlp", "version", "release", "beta", "nightly"),
        "quality" to listOf("format", "resolution", "bitrate", "codec", "container", "4k", "1080p"),
        "mp3" to listOf("audio", "format", "container", "bitrate"),
        "mp4" to listOf("video", "format", "container", "codec"),
        "mkv" to listOf("video", "container", "multi-audio"),
        "vibration" to listOf("haptic", "haptics", "feedback"),
        "haptics" to listOf("vibration", "feedback"),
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
