package com.deniscerri.ytdl.util

import java.util.Locale

enum class YtDlpErrorCategory {
    BOT_CHECK_COOKIES,
    LOGIN_REQUIRED,
    UNAVAILABLE,
    NETWORK_OR_RATE_LIMIT,
    GENERIC,
}

data class ClassifiedYtDlpError(
    val category: YtDlpErrorCategory,
    val headline: String,
    val detail: String,
    val cleanErrorLine: String,
    val requiresCookies: Boolean,
)

/**
 * Classifies raw yt-dlp / extractor error output into concise, actionable messages while
 * stripping benign Android linker/runtime warnings (`WARNING: linker: ... libc++_shared.so`)
 * that otherwise push the real `ERROR:` line off-screen.
 */
object YtDlpErrorClassifier {

    private val ANSI_REGEX = Regex("""\u001B\[[0-9;]*m""")

    fun extractCleanErrorLine(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val lines = ANSI_REGEX.replace(raw, "")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { isBenignNoiseLine(it) }
            .toList()
        if (lines.isEmpty()) return ""
        val explicitError = lines.lastOrNull {
            it.startsWith("ERROR:", ignoreCase = true) ||
                it.contains("ERROR:", ignoreCase = true)
        }
        val chosen = explicitError ?: lines.last()
        return chosen
            .replace(Regex("""^ERROR:\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun classify(raw: String?): ClassifiedYtDlpError {
        val clean = extractCleanErrorLine(raw)
        val normalized = (clean.ifBlank { raw.orEmpty() })
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .lowercase(Locale.ROOT)

        return when {
            isBotDetection(normalized) -> ClassifiedYtDlpError(
                category = YtDlpErrorCategory.BOT_CHECK_COOKIES,
                headline = "Bot detection — cookies required",
                detail = "YouTube flagged this request as automated traffic. Use Cookie Center to enable or sign in with cookies.",
                cleanErrorLine = clean,
                requiresCookies = true,
            )

            isLoginRequired(normalized) -> ClassifiedYtDlpError(
                category = YtDlpErrorCategory.LOGIN_REQUIRED,
                headline = "Sign-in / cookies required",
                detail = clean.take(160).ifBlank {
                    "This media requires signed-in account cookies to access."
                },
                cleanErrorLine = clean,
                requiresCookies = true,
            )

            isUnavailable(normalized) -> ClassifiedYtDlpError(
                category = YtDlpErrorCategory.UNAVAILABLE,
                headline = "Video unavailable",
                detail = clean.take(160).ifBlank { "This video is unavailable or geo-restricted." },
                cleanErrorLine = clean,
                requiresCookies = false,
            )

            isNetworkOrRateLimit(normalized) -> ClassifiedYtDlpError(
                category = YtDlpErrorCategory.NETWORK_OR_RATE_LIMIT,
                headline = "Network or rate-limit error",
                detail = clean.take(160).ifBlank { "Connection failed or was rate-limited. Retry shortly." },
                cleanErrorLine = clean,
                requiresCookies = false,
            )

            else -> ClassifiedYtDlpError(
                category = YtDlpErrorCategory.GENERIC,
                headline = "Failed to fetch",
                detail = clean.take(160).ifBlank { "Could not extract media information." },
                cleanErrorLine = clean,
                requiresCookies = false,
            )
        }
    }

    private fun isBenignNoiseLine(line: String): Boolean {
        val lower = line.lowercase(Locale.ROOT)
        return lower.startsWith("warning: linker:") ||
            lower.startsWith("linker: warning:") ||
            lower.contains("libc++_shared.so") ||
            lower.contains("unsupported flags dt_flags_1") ||
            lower.contains("unused dt entry") ||
            lower.startsWith("warning: [") && !lower.contains("sign in") && !lower.contains("bot")
    }

    private fun isBotDetection(lower: String): Boolean =
        "sign in to confirm you're not a bot" in lower ||
            "confirm you're not a bot" in lower ||
            "not a bot" in lower && ("sign in" in lower || "cookies" in lower || "youtube" in lower) ||
            "use --cookies-from-browser or --cookies" in lower ||
            "bot detection" in lower

    private fun isLoginRequired(lower: String): Boolean =
        "confirm your age" in lower ||
            "sign in to confirm your age" in lower ||
            "sign in to view" in lower ||
            "login required" in lower ||
            "authentication required" in lower ||
            "members-only" in lower ||
            "private video" in lower ||
            "http error 401" in lower ||
            "only available to music premium" in lower

    private fun isUnavailable(lower: String): Boolean =
        "video unavailable" in lower ||
            "not available in your country" in lower ||
            "has been removed" in lower ||
            "removed by the uploader" in lower ||
            "unsupported url" in lower

    private fun isNetworkOrRateLimit(lower: String): Boolean =
        "http error 429" in lower ||
            "too many requests" in lower ||
            "timed out" in lower ||
            "unable to resolve" in lower ||
            "connection reset" in lower ||
            "network is unreachable" in lower ||
            "failed to resolve" in lower
}
