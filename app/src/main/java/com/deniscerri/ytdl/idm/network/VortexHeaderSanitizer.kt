package com.deniscerri.ytdl.idm.network

import com.deniscerri.ytdl.cb.CbOutsideCookieFilter
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Locale

/**
 * Security & header hygiene utilities for Vortex HTTP transfers:
 * - Strictly enforces `http://` and `https://` schemes (rejecting `file://`, `content://`, etc.).
 * - Sanitizes untrusted captured headers (strips CR/LF injection and hop-by-hop headers).
 * - Converts Netscape cookies to scoped HTTP `Cookie` headers respecting domain, path, `Secure`,
 *   and expiry rules via [CbOutsideCookieFilter].
 * - Performs manual redirect following (max 8 hops) that re-checks VPN Kill-Switch on every hop,
 *   optionally enforces an allowed-host predicate (e.g. `*.googlevideo.com` for SABR), and strips
 *   `Cookie`, `Authorization`, and `Proxy-Authorization` whenever a redirect crosses hosts or
 *   downgrades HTTPS -> HTTP.
 */
object VortexHeaderSanitizer {

    private const val MAX_REDIRECTS = 8

    private val FORBIDDEN_HEADER_NAMES = setOf(
        "host",
        "content-length",
        "transfer-encoding",
        "connection",
        "keep-alive",
        "proxy-connection",
        "te",
        "trailer",
        "upgrade",
        "range",
        "if-range",
        "cookie",
    )

    private val SENSITIVE_CROSS_HOST_HEADERS = setOf(
        "cookie",
        "authorization",
        "proxy-authorization",
    )

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    fun parseAllowedHttpUrl(rawUrl: String): HttpUrl? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        val scheme = parsed.scheme.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        return parsed
    }

    fun isSafeHttpUrl(rawUrl: String): Boolean = parseAllowedHttpUrl(rawUrl) != null

    fun sanitizeHeaders(rawHeaders: Map<String, String>): Map<String, String> {
        if (rawHeaders.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(rawHeaders.size)
        for ((k, v) in rawHeaders) {
            val name = k.trim()
            if (name.isEmpty()) continue
            val lower = name.lowercase(Locale.ROOT)
            if (lower in FORBIDDEN_HEADER_NAMES) continue
            if (containsControlChars(name) || containsControlChars(v)) continue
            out[name] = v.trim()
        }
        return out
    }

    fun sanitizeCookieHeader(rawCookieHeader: String?): String {
        val trimmed = rawCookieHeader?.trim().orEmpty()
        if (trimmed.isEmpty() || containsControlChars(trimmed)) return ""
        return trimmed
    }

    /**
     * Builds an RFC 6265 `Cookie` header string from a Netscape HTTP cookie jar, strictly scoped
     * to [targetUrl]'s host, path, scheme (`Secure`), and expiration timestamp.
     */
    fun netscapeToCookieHeader(
        netscapeCookies: String?,
        targetUrl: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): String {
        if (netscapeCookies.isNullOrBlank()) return ""
        val parsed = parseAllowedHttpUrl(targetUrl) ?: return ""
        val targetHost = parsed.host.lowercase(Locale.ROOT)
        val targetPath = parsed.encodedPath.ifEmpty { "/" }
        val isHttps = parsed.isHttps

        val pairs = LinkedHashMap<String, String>()
        for (rawLine in netscapeCookies.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val isHttpOnly = trimmed.startsWith("#HttpOnly_", ignoreCase = true)
            if (trimmed.startsWith("#") && !isHttpOnly) continue
            val body = if (isHttpOnly) trimmed.substring("#HttpOnly_".length) else trimmed
            val cols = body.split('\t')
            if (cols.size < 7) continue

            val domain = cols[0].trim()
            val includeSubdomains = cols[1].trim().equals("TRUE", ignoreCase = true)
            val cookiePath = cols[2].trim().ifEmpty { "/" }
            val secureOnly = cols[3].trim().equals("TRUE", ignoreCase = true)
            val expiry = cols[4].trim().toLongOrNull() ?: 0L
            val name = cols[5].trim()
            val value = cols[6].trim()

            if (name.isEmpty() || containsControlChars(name) || containsControlChars(value)) continue
            if (value.equals("deleted", ignoreCase = true)) continue
            if (secureOnly && !isHttps) continue
            if (expiry > 0L && nowEpochSec > 0L && expiry < nowEpochSec) continue
            if (!CbOutsideCookieFilter.isCookieDomainAllowedForTarget(domain, targetHost, includeSubdomains)) {
                continue
            }
            if (!pathMatches(targetPath, cookiePath)) continue
            pairs.putIfAbsent(name, value)
        }
        if (pairs.isEmpty()) return ""
        return pairs.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    }

    /**
     * Resolves an effective `Cookie` header for [targetUrl] combining explicit cookie header
     * (ONLY when [targetUrl] shares the same origin host as [originalHost]) and Netscape cookies
     * filtered for [targetUrl].
     */
    fun resolveCookieHeaderForUrl(
        targetUrl: String,
        originalUrl: String?,
        explicitCookieHeader: String?,
        netscapeCookies: String?,
    ): String {
        val targetParsed = parseAllowedHttpUrl(targetUrl) ?: return ""
        val origParsed = originalUrl?.let { parseAllowedHttpUrl(it) }
        val sameHost = origParsed != null &&
            origParsed.host.equals(targetParsed.host, ignoreCase = true) &&
            (!origParsed.isHttps || targetParsed.isHttps)

        if (sameHost) {
            val clean = sanitizeCookieHeader(explicitCookieHeader)
            if (clean.isNotEmpty()) return clean
        }
        return netscapeToCookieHeader(netscapeCookies, targetUrl)
    }

    class VpnBlockedException(message: String = "VPN Kill-Switch active — reconnect VPN first") : IOException(message)

    class DisallowedRedirectException(message: String) : IOException(message)

    /**
     * Executes [initialRequest] with manual redirect handling:
     * - Re-checks [isVpnBlocked] before every hop.
     * - Validates redirect target scheme (`http`/`https`) and optional [allowedHostPredicate].
     * - Strips `Cookie`, `Authorization`, and `Proxy-Authorization` whenever host changes or
     *   scheme downgrades from HTTPS to HTTP.
     * - Re-attaches domain-scoped Netscape cookies on redirects if [netscapeCookies] is supplied.
     */
    fun executeWithSafeRedirects(
        client: OkHttpClient,
        initialRequest: Request,
        isVpnBlocked: () -> Boolean = { false },
        netscapeCookies: String? = null,
        allowedHostPredicate: ((HttpUrl) -> Boolean)? = null,
        maxRedirects: Int = MAX_REDIRECTS,
    ): Response {
        var currentRequest = initialRequest
        var hop = 0
        while (true) {
            if (isVpnBlocked()) {
                throw VpnBlockedException()
            }
            val currentUrl = currentRequest.url
            val scheme = currentUrl.scheme.lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https") {
                throw DisallowedRedirectException("Blocked non-HTTP scheme: $scheme")
            }
            if (allowedHostPredicate != null && !allowedHostPredicate(currentUrl)) {
                throw DisallowedRedirectException("Blocked request to disallowed host: ${currentUrl.host}")
            }

            val response = client.newCall(currentRequest).execute()
            val code = response.code
            if (code !in REDIRECT_CODES) {
                return response
            }
            val location = response.header("Location")?.trim()
            if (location.isNullOrEmpty() || hop >= maxRedirects) {
                return response
            }
            val nextUrl = currentUrl.resolve(location)
            if (nextUrl == null) {
                response.close()
                throw DisallowedRedirectException("Invalid redirect target")
            }
            val nextScheme = nextUrl.scheme.lowercase(Locale.ROOT)
            if (nextScheme != "http" && nextScheme != "https") {
                response.close()
                throw DisallowedRedirectException("Blocked redirect to non-HTTP scheme: $nextScheme")
            }
            if (allowedHostPredicate != null && !allowedHostPredicate(nextUrl)) {
                response.close()
                throw DisallowedRedirectException("Blocked redirect to disallowed host: ${nextUrl.host}")
            }
            response.close()

            val sameHost = nextUrl.host.equals(currentUrl.host, ignoreCase = true)
            val downgraded = currentUrl.isHttps && !nextUrl.isHttps
            val nextBuilder = currentRequest.newBuilder().url(nextUrl)

            if (code == 303 || ((code == 301 || code == 302) && currentRequest.method == "POST")) {
                nextBuilder.method("GET", null)
                nextBuilder.removeHeader("Content-Type")
                nextBuilder.removeHeader("Content-Length")
            }

            if (!sameHost || downgraded) {
                for (sensitive in SENSITIVE_CROSS_HOST_HEADERS) {
                    nextBuilder.removeHeader(sensitive)
                }
                if (!netscapeCookies.isNullOrBlank()) {
                    val scoped = netscapeToCookieHeader(netscapeCookies, nextUrl.toString())
                    if (scoped.isNotEmpty()) {
                        nextBuilder.header("Cookie", scoped)
                    }
                }
            }

            currentRequest = nextBuilder.build()
            hop++
        }
    }

    private fun pathMatches(requestPath: String, cookiePath: String): Boolean {
        if (cookiePath == "/" || requestPath == cookiePath) return true
        if (!requestPath.startsWith(cookiePath)) return false
        return cookiePath.endsWith("/") ||
            (requestPath.length > cookiePath.length && requestPath[cookiePath.length] == '/')
    }

    private fun containsControlChars(s: String): Boolean {
        for (ch in s) {
            if (ch == '\r' || ch == '\n' || ch == '\u0000') return true
        }
        return false
    }
}
