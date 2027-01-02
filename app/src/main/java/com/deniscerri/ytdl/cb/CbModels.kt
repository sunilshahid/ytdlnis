package com.deniscerri.ytdl.cb

import com.deniscerri.ytdl.vault.VaultTheftSensitivity
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class CbAuthMode {
    LINKED_TO_VAULT,
    STANDALONE,
}

enum class CbStorageMode {
    EPHEMERAL,
    ENCRYPTED_SESSION,
}

enum class CbDockPosition {
    BOTTOM,
    TOP,
}

enum class CbFireBehavior {
    DIRECT_BURN,
    CONFIRM_BEFORE_BURN,
}

enum class CbDownloadAction {
    ASK_CONFIG_SHEET,
    DIRECT_PRESET,
}

enum class CbDownloadEngine(
    val displayName: String,
    val shortLabel: String,
    val subtitle: String,
) {
    VORTEX_IDM(
        displayName = "Vortex Engine (IDM)",
        shortLabel = "Vortex",
        subtitle = "Real-time stream sniffer & multi-connection accelerator",
    ),
    YT_DLP(
        displayName = "yt-dlp",
        shortLabel = "yt-dlp",
        subtitle = "Classic extractor for 1,000+ supported sites",
    ),
}

enum class CbDownloadDestination {
    PRIVATE_VAULT,
    REGULAR_DOWNLOADS,
}

enum class CbCookieSource {
    TAB_COOKIES,
    NO_COOKIES,
    APP_COOKIES,
}

enum class CbTabViewStyle {
    PRIVACY_CARDS,
    VISUAL_THUMBNAILS,
}

enum class CbDohProvider(val displayName: String, val trrUri: String) {
    OFF("Off (System / VPN DNS)", ""),
    CLOUDFLARE("Cloudflare (1.1.1.1)", "https://mozilla.cloudflare-dns.com/dns-query"),
    QUAD9("Quad9 (9.9.9.9)", "https://dns.quad9.net/dns-query"),
    NEXTDNS("NextDNS", "https://firefox.dns.nextdns.io/"),
}

enum class CbSearchEngine(
    val displayName: String,
    val queryUrlTemplate: String,
    val homeHint: String,
) {
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q=%s", "duckduckgo.com"),
    STARTPAGE("Startpage", "https://www.startpage.com/sp/search?query=%s", "startpage.com"),
    BRAVE("Brave Search", "https://search.brave.com/search?q=%s", "search.brave.com"),
    QWANT("Qwant", "https://www.qwant.com/?q=%s", "qwant.com"),
    CUSTOM("Custom (SearXNG / URL)", "", "https://search.example/?q=%s");

    fun buildSearchUrl(query: String, customTemplate: String = ""): String {
        val encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
        val template = if (this == CUSTOM && customTemplate.contains("%s")) {
            customTemplate.trim()
        } else {
            DUCKDUCKGO.queryUrlTemplate.takeIf { this == CUSTOM } ?: queryUrlTemplate
        }
        return template.replace("%s", encoded)
    }

    companion object {
        private val SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*$")
        private val HOST_LIKE_REGEX = Regex(
            "^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d+)?(/.*)?$"
        )
        private val IP_OR_LOCALHOST_REGEX = Regex(
            "^(localhost|(\\d{1,3}\\.){3}\\d{1,3})(:\\d+)?(/.*)?$"
        )

        /**
         * Resolves raw address-bar text into a safe navigation URL without sending any
         * intermediate keystrokes over the network.
         */
        fun resolveNavigationInput(
            rawInput: String,
            engine: CbSearchEngine,
            customTemplate: String = "",
        ): String {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return "about:blank"

            // Block dangerous/privileged schemes typed directly in the address bar.
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower.startsWith("javascript:") ||
                lower.startsWith("data:") ||
                lower.startsWith("file:") ||
                lower.startsWith("content:") ||
                lower.startsWith("chrome:") ||
                lower.startsWith("resource:")
            ) {
                return engine.buildSearchUrl(trimmed, customTemplate)
            }

            if (SCHEME_REGEX.matches(trimmed)) {
                return if (lower.startsWith("http://") || lower.startsWith("https://")) {
                    trimmed
                } else {
                    engine.buildSearchUrl(trimmed, customTemplate)
                }
            }

            if (!trimmed.contains(' ')) {
                if (IP_OR_LOCALHOST_REGEX.matches(trimmed)) {
                    return "http://$trimmed"
                }
                if (HOST_LIKE_REGEX.matches(trimmed)) {
                    return "https://$trimmed"
                }
            }

            return engine.buildSearchUrl(trimmed, customTemplate)
        }
    }
}

/**
 * Opaque profile slot isolating Primary, Decoy, and Standalone encrypted browser state.
 * Uses opaque on-disk slot IDs so presence of Primary vs Decoy cannot be inferred from filenames.
 */
enum class CbProfileSlot(val slotId: String, val aadLabel: String) {
    PRIMARY("s0", "ytdlnis-cb-slot-primary-v1"),
    DECOY("s1", "ytdlnis-cb-slot-decoy-v1"),
    STANDALONE("s0", "ytdlnis-cb-slot-standalone-v1"),
}

/**
 * Minimal unencrypted metadata required strictly before unlock (setup state, auth mode,
 * dock layout, VPN gate preference, and snatch detector sensitivity).
 * Never stores URLs, search engines, bookmarks, Fireproof domains, or cookies.
 */
data class CbPublicMeta(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val initialized: Boolean = false,
    val authMode: CbAuthMode = CbAuthMode.LINKED_TO_VAULT,
    val dockPosition: CbDockPosition = CbDockPosition.BOTTOM,
    val vpnReminderEnabled: Boolean = true,
    val vpnKillSwitchEnabled: Boolean = false,
    val theftSensitivity: VaultTheftSensitivity = VaultTheftSensitivity.BALANCED,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Full browser preferences stored strictly AES-256-GCM encrypted under the session BDK.
 */
data class CbEncryptedSettings(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val searchEngine: CbSearchEngine = CbSearchEngine.DUCKDUCKGO,
    val customSearchUrl: String = "",
    val liveSearchSuggestions: Boolean = false,
    val storageMode: CbStorageMode = CbStorageMode.EPHEMERAL,
    val persistCookies: Boolean = true,
    val persistBookmarks: Boolean = true,
    val persistTabs: Boolean = false,
    val fireBehavior: CbFireBehavior = CbFireBehavior.DIRECT_BURN,
    val keepBookmarksOnFire: Boolean = true,
    val downloadAction: CbDownloadAction = CbDownloadAction.ASK_CONFIG_SHEET,
    val dontFetchData: Boolean = false,
    val downloadDestination: CbDownloadDestination = CbDownloadDestination.PRIVATE_VAULT,
    val downloadEngine: CbDownloadEngine = CbDownloadEngine.YT_DLP,
    val vortexConnections: Int = 8,
    val vortexDeepSniffing: Boolean = true,
    val directPresetQuality: Int = 1080,
    val directPresetAudioOnly: Boolean = false,
    val tabViewStyle: CbTabViewStyle = CbTabViewStyle.PRIVACY_CARDS,
    val dohProvider: CbDohProvider = CbDohProvider.OFF,
    val strictAntiFingerprinting: Boolean = false,
    val autoLockSeconds: Int = 0,
    val allowExternalLinks: Boolean = false,
    val clipboardAutoClear: Boolean = true,
    val desktopModeDefault: Boolean = false,
    val screenshotProtectionEnabled: Boolean = true,
    val safeBrowsingEnabled: Boolean = true,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

data class CbCookieEntry(
    val name: String = "",
    val value: String = "",
    val domain: String = "",
    val path: String = "/",
    val expiresAtEpochSec: Long? = null,
    val secure: Boolean = true,
    val httpOnly: Boolean = false,
    val sameSite: String = "lax",
    val firstPartyDomain: String = "",
    val partitionTopLevelSite: String = "",
)

data class CbBookmarkEntry(
    val id: String = "",
    val title: String = "",
    val url: String = "",
    val addedAtMs: Long = 0L,
)

data class CbTabSnapshot(
    val id: String = "",
    val url: String = "",
    val title: String = "",
    val isActive: Boolean = false,
)

data class CbPersistedState(
    val schemaVersion: Int = 1,
    val cookies: List<CbCookieEntry> = emptyList(),
    val bookmarks: List<CbBookmarkEntry> = emptyList(),
    val fireproofDomains: Set<String> = emptySet(),
    val tabs: List<CbTabSnapshot> = emptyList(),
    val updatedAtMs: Long = 0L,
)

/**
 * Standalone Confidential Browser cryptographic envelope (when not linked to Private Vault).
 */
data class CbStandaloneEnvelope(
    val version: Int = 1,
    val kdf: String = KDF_ARGON2ID,
    val kdfIterations: Int = 3,
    val kdfMemoryKiB: Int = 65_536,
    val kdfParallelism: Int = 4,
    val saltB64: String = "",
    val wrappedBdkIvB64: String = "",
    val wrappedBdkCtB64: String = "",
    val recoverySaltB64: String = "",
    val recoveryWrappedBdkIvB64: String = "",
    val recoveryWrappedBdkCtB64: String = "",
    val failedAttempts: Int = 0,
    val lockoutUntilMs: Long = 0L,
    val lockoutScheduledAtMs: Long = 0L,
    val lockoutUntilElapsedMs: Long = 0L,
    val lockoutBootCount: Int = -1,
    val createdAtMs: Long = 0L,
) {
    /**
     * Reboot-safe & clock-tamper-resistant lockout computation (HIGH-14):
     * - Same boot: enforces `maxOf(wallRemaining, sameBootMonotonicRemaining)`.
     * - Across reboot: enforces `maxOf(wallRemaining, postBootMonotonicRemaining)` using
     *   `scheduledDuration = lockoutUntilMs - lockoutScheduledAtMs` so rebooting + advancing the
     *   wall clock can never bypass backoff.
     */
    fun remainingLockoutMs(nowWallMs: Long, nowElapsedMs: Long, currentBootCount: Int): Long {
        if (lockoutUntilMs <= 0L) return 0L
        val wallRem = (lockoutUntilMs - nowWallMs).coerceAtLeast(0L)
        val sameBootMonoRem = if (lockoutUntilElapsedMs > 0L && lockoutBootCount >= 0 && currentBootCount == lockoutBootCount) {
            (lockoutUntilElapsedMs - nowElapsedMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val postBootMonoRem = if (lockoutScheduledAtMs > 0L &&
            lockoutUntilMs > lockoutScheduledAtMs &&
            lockoutBootCount >= 0 &&
            currentBootCount >= 0 &&
            currentBootCount != lockoutBootCount &&
            nowElapsedMs >= 0L
        ) {
            val scheduledDuration = (lockoutUntilMs - lockoutScheduledAtMs).coerceAtLeast(0L)
            (scheduledDuration - nowElapsedMs).coerceAtLeast(0L)
        } else {
            0L
        }
        return maxOf(wallRem, sameBootMonoRem, postBootMonoRem)
    }

    companion object {
        const val KDF_ARGON2ID = "argon2id"
        const val KDF_PBKDF2 = "pbkdf2"
    }
}

/**
 * Safe host extraction and Fireproof domain matching without suffix-spoofing bugs.
 */
object CbDomainMatcher {

    fun normalizeDomain(raw: String): String {
        val trimmed = raw.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return ""
        val host = if (trimmed.contains("://")) {
            val parsed = runCatching { URI(trimmed).host }.getOrNull().orEmpty()
            if (parsed.isNotEmpty()) {
                parsed
            } else {
                // MED-11: Resilient fallback when query/fragment contains unescaped characters
                // that cause java.net.URI to throw URISyntaxException.
                val authority = trimmed.substringAfter("://")
                    .substringBefore('/')
                    .substringBefore('?')
                    .substringBefore('#')
                    .substringAfterLast('@')
                if (authority.startsWith("[")) {
                    authority.substringBefore(']').trimStart('[')
                } else {
                    authority.substringBefore(':')
                }
            }
        } else {
            trimmed.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        }
        return host.trimStart('.').trimEnd('.')
    }

    fun extractHostFromUrl(url: String): String = normalizeDomain(url)

    /**
     * Returns true iff [candidateHostOrDomain] equals a Fireproof domain or is a strict
     * subdomain of it (`www.example.com` matches `example.com`; `notexample.com` does NOT).
     */
    fun isFireproof(candidateHostOrDomain: String, fireproofDomains: Set<String>): Boolean {
        val candidate = normalizeDomain(candidateHostOrDomain)
        if (candidate.isEmpty() || fireproofDomains.isEmpty()) return false
        for (rawAllowed in fireproofDomains) {
            val allowed = normalizeDomain(rawAllowed)
            if (allowed.isEmpty()) continue
            if (candidate == allowed || candidate.endsWith(".$allowed")) {
                return true
            }
        }
        return false
    }
}

/**
 * Safe extraction URL normalizer & YouTube signed-in cookie detector for Confidential Browser.
 *
 * - Leaves ALL non-YouTube URLs 100% byte-for-byte untouched so auth tokens, video IDs, and
 *   query parameters across yt-dlp's 1,000+ supported sites are never broken.
 * - Surgically canonicalizes single-video YouTube watch/short-link URLs (e.g. mobile Radio/Mix
 *   URLs like `m.youtube.com/watch?v=...&list=RD...&start_radio=1&pp=...`) to
 *   `https://www.youtube.com/watch?v=<11-char-id>`, while leaving `/playlist?list=...`,
 *   `/shorts/...`, `/live/...`, and channel URLs untouched.
 * - Detects genuine signed-in YouTube session cookies so anonymous GeckoView guest cookies
 *   (`VISITOR_INFO1_LIVE`, `SOCS`, etc.) are never mixed with an anonymous PoToken.
 */
object CbUrlNormalizer {

    private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[a-zA-Z0-9_-]{11}$")
    private val SIGNED_IN_YT_COOKIE_NAMES = setOf(
        "SID",
        "HSID",
        "SSID",
        "APISID",
        "SAPISID",
        "__Secure-1PSID",
        "__Secure-3PSID",
        "__Secure-1PAPISID",
        "__Secure-3PAPISID",
        "LOGIN_INFO",
    )

    fun isYoutubeHost(hostOrUrl: String): Boolean {
        val host = CbDomainMatcher.normalizeDomain(hostOrUrl)
        return host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    fun normalizeForExtraction(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return trimmed

        // Never touch non-YouTube URLs — query strings often hold video IDs or signed tokens.
        if (!isYoutubeHost(host)) return trimmed

        val path = uri.rawPath.orEmpty()
        if (host == "youtu.be") {
            val candidateId = path.trim('/').substringBefore('/')
            return if (YOUTUBE_VIDEO_ID_REGEX.matches(candidateId)) {
                "https://www.youtube.com/watch?v=$candidateId"
            } else {
                trimmed
            }
        }

        // Only canonicalize single-video `/watch` URLs (leave `/playlist`, `/shorts`, `/live`, etc. intact).
        if (path.equals("/watch", ignoreCase = true) || path.equals("/watch/", ignoreCase = true)) {
            val rawQuery = uri.rawQuery.orEmpty()
            val videoId = rawQuery
                .split('&')
                .asSequence()
                .mapNotNull { pair ->
                    val eq = pair.indexOf('=')
                    if (eq <= 0) null
                    else pair.substring(0, eq) to pair.substring(eq + 1)
                }
                .firstOrNull { (k, _) -> k == "v" }
                ?.second
                ?.substringBefore('#')
            if (videoId != null && YOUTUBE_VIDEO_ID_REGEX.matches(videoId)) {
                return "https://www.youtube.com/watch?v=$videoId"
            }
        }

        return trimmed
    }

    fun extractYoutubeVideoId(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
        if (!isYoutubeHost(host)) return null
        val path = uri.rawPath.orEmpty()
        if (host == "youtu.be") {
            val id = path.trim('/').substringBefore('/')
            return id.takeIf { YOUTUBE_VIDEO_ID_REGEX.matches(it) }
        }
        if (path.startsWith("/shorts/", ignoreCase = true) || path.startsWith("/live/", ignoreCase = true)) {
            val id = path.substringAfter('/', "").substringAfter('/', "").substringBefore('/')
            return id.takeIf { YOUTUBE_VIDEO_ID_REGEX.matches(it) }
        }
        val query = uri.rawQuery.orEmpty()
        val v = query.split('&')
            .asSequence()
            .mapNotNull { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) null else pair.substring(0, eq) to pair.substring(eq + 1)
            }
            .firstOrNull { (k, _) -> k == "v" }
            ?.second
            ?.substringBefore('#')
        return v?.takeIf { YOUTUBE_VIDEO_ID_REGEX.matches(it) }
    }

    /**
     * Returns true when [prevUrl] and [nextUrl] refer to the same logical media document so SPA
     * hash/timestamp/query tweaks do not wipe sniffed streams, while switching to a new page or
     * a new YouTube `?v=` / `/shorts/` video ID cleanly resets captured media.
     */
    fun isSameLogicalDocument(prevUrl: String, nextUrl: String): Boolean {
        val a = prevUrl.trim()
        val b = nextUrl.trim()
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val uriA = runCatching { URI(a) }.getOrNull() ?: return false
        val uriB = runCatching { URI(b) }.getOrNull() ?: return false
        val hostA = uriA.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        val hostB = uriB.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (hostA != hostB) return false
        val pathA = (uriA.rawPath ?: "/").trimEnd('/').ifEmpty { "/" }
        val pathB = (uriB.rawPath ?: "/").trimEnd('/').ifEmpty { "/" }
        if (pathA != pathB) return false
        if (isYoutubeHost(hostA)) {
            return extractYoutubeVideoId(a) == extractYoutubeVideoId(b)
        }
        return true
    }

    /**
     * Returns true iff [netscapeCookies] contains at least one non-empty, non-deleted YouTube/Google
     * authentication cookie (including `#HttpOnly_` entries). Guest-only cookies (`VISITOR_INFO1_LIVE`,
     * `SOCS`, `YSC`, `PREF`, `CONSENT`) return false so they are never mixed with PoTokens.
     */
    fun hasSignedInYoutubeCookies(netscapeCookies: String?): Boolean {
        if (netscapeCookies.isNullOrBlank()) return false
        for (rawLine in netscapeCookies.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val normalizedLine = when {
                trimmed.startsWith("#HttpOnly_", ignoreCase = true) -> trimmed.substring("#HttpOnly_".length)
                trimmed.startsWith("#") -> continue
                else -> trimmed
            }
            val cols = normalizedLine.split('\t')
            if (cols.size < 7) continue
            val domain = cols[0].trim().lowercase(Locale.ROOT).trimStart('.')
            val isYtOrGoogle = domain == "youtube.com" || domain.endsWith(".youtube.com") ||
                domain == "google.com" || domain.endsWith(".google.com")
            if (!isYtOrGoogle) continue
            val name = cols[5].trim()
            val value = cols[6].trim()
            if (name in SIGNED_IN_YT_COOKIE_NAMES &&
                value.isNotEmpty() &&
                !value.equals("deleted", ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }
}
