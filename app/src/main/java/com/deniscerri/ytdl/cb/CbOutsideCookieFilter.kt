package com.deniscerri.ytdl.cb

import java.util.Locale

/**
 * Strict per-website Netscape HTTP cookie filter used whenever outside Cookie Center cookies
 * are explicitly opted in for a download or format fetch.
 *
 * Security invariants:
 * - Cookies are filtered strictly per Netscape line against the target URL's host so cookies
 *   belonging to one site (e.g. YouTube) are NEVER sent to any unrelated website, and cookies
 *   from unrelated sites are NEVER sent to YouTube.
 * - Suffix spoofing (`evil-youtube.com`, `youtube.com.attacker.com`) is rejected.
 * - Bare TLDs and multi-label public suffixes (`.com`, `.co.uk`, `.com.au`, `.github.io`, etc.)
 *   are rejected so overbroad or shared-host cookies can never leak across tenants.
 * - Distinct unrelated subdomains on the same site (e.g. host-only `admin.example.com` cookie
 *   when downloading `video.example.com`) are rejected unless the cookie applies to parent/apex.
 * - Expired non-session cookies are dropped, and duplicate `(domain, path, name)` entries retain
 *   the first (freshest) entry.
 */
object CbOutsideCookieFilter {

    private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    /**
     * Common 2-label ccTLD and shared-hosting public suffixes where eTLD+1 requires 3 labels.
     * Prevents cookies for `a.co.uk` or `a.github.io` from ever matching `b.co.uk` or `b.github.io`.
     */
    private val MULTI_LABEL_PUBLIC_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk", "ltd.uk", "plc.uk", "sch.uk",
        "com.au", "net.au", "org.au", "edu.au", "gov.au", "asn.au", "id.au",
        "co.nz", "net.nz", "org.nz", "govt.nz", "ac.nz",
        "co.jp", "ne.jp", "or.jp", "go.jp", "ac.jp", "ed.jp", "gr.jp",
        "co.kr", "or.kr", "go.kr", "ne.kr", "ac.kr",
        "co.in", "net.in", "org.in", "firm.in", "gen.in", "ind.in", "ac.in", "gov.in",
        "com.br", "net.br", "org.br", "gov.br", "edu.br",
        "com.mx", "org.mx", "gob.mx", "edu.mx", "net.mx",
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
        "com.hk", "org.hk", "edu.hk", "gov.hk", "net.hk",
        "com.tw", "org.tw", "edu.tw", "gov.tw", "net.tw",
        "com.sg", "org.sg", "edu.sg", "gov.sg", "net.sg",
        "co.za", "org.za", "gov.za", "ac.za", "net.za",
        "co.il", "org.il", "net.il", "ac.il", "gov.il",
        "co.id", "or.id", "ac.id", "go.id", "web.id", "my.id",
        "co.th", "or.th", "ac.th", "go.th", "in.th",
        "com.tr", "org.tr", "gov.tr", "edu.tr", "net.tr", "gen.tr",
        "com.ar", "org.ar", "gob.ar", "edu.ar", "net.ar",
        "com.co", "org.co", "gov.co", "edu.co", "net.co",
        "com.pe", "org.pe", "gob.pe", "edu.pe", "net.pe",
        "com.ve", "org.ve", "gob.ve", "edu.ve",
        "com.pk", "org.pk", "gov.pk", "edu.pk", "net.pk",
        "com.bd", "org.bd", "gov.bd", "edu.bd", "net.bd",
        "com.my", "org.my", "gov.my", "edu.my", "net.my",
        "com.ph", "org.ph", "gov.ph", "edu.ph", "net.ph",
        "com.vn", "org.vn", "gov.vn", "edu.vn", "net.vn",
        "com.sa", "org.sa", "gov.sa", "edu.sa", "net.sa",
        "com.eg", "org.eg", "gov.eg", "edu.eg", "net.eg",
        "com.ng", "org.ng", "gov.ng", "edu.ng", "net.ng",
        "com.pl", "net.pl", "org.pl", "edu.pl", "gov.pl",
        "com.ua", "org.ua", "net.ua", "gov.ua", "edu.ua",
        "com.es", "org.es", "nom.es", "gob.es", "edu.es",
        "co.ke", "or.ke", "go.ke", "ac.ke",
        "com.np", "com.lk", "com.gh", "com.cy", "com.mt", "com.gr", "com.ro", "com.hr", "com.pt",
        "github.io", "gitlab.io", "pages.dev", "vercel.app", "netlify.app", "herokuapp.com",
        "appspot.com", "cloudfront.net", "amazonaws.com", "azurewebsites.net", "firebaseapp.com",
        "web.app", "workers.dev", "blogspot.com", "wordpress.com", "tumblr.com",
    )

    private val COMMON_SITE_SUBDOMAINS = setOf("www", "m", "mobile", "music", "old", "new")
    private val ALIAS_AUTH_SUBDOMAINS = setOf("www", "m", "mobile", "music", "accounts", "consent")

    /**
     * Explicit same-platform alias map ONLY for major video platforms whose auth/short-link
     * hosts span known first-party domains. Directional where appropriate:
     * - Visiting `youtube.com` / `youtu.be` allows YouTube + Google auth cookies (needed by yt-dlp
     *   for YouTube consent/account handoffs), while visiting `google.com` NEVER receives YouTube
     *   cookies and visiting any third-party site NEVER receives YouTube or Google cookies.
     */
    private fun allowedRegistrableDomainsForTarget(targetRegistrable: String): Set<String> =
        when (targetRegistrable) {
            "youtube.com", "youtu.be", "youtube-nocookie.com" -> setOf(
                "youtube.com",
                "youtu.be",
                "youtube-nocookie.com",
                "googlevideo.com",
                "google.com",
            )
            "x.com", "twitter.com" -> setOf("x.com", "twitter.com")
            "reddit.com", "redd.it" -> setOf("reddit.com", "redd.it")
            "facebook.com", "fb.watch", "fb.com" -> setOf("facebook.com", "fb.watch", "fb.com")
            "instagram.com", "instagr.am" -> setOf("instagram.com", "instagr.am")
            else -> setOf(targetRegistrable)
        }

    fun isIpOrLocalHost(host: String): Boolean {
        val h = host.trim().lowercase(Locale.ROOT)
        if (h.isEmpty()) return true
        if (h == "localhost" || h.endsWith(".localhost")) return true
        if (h.contains(':')) return true // IPv6
        return IPV4_REGEX.matches(h)
    }

    /**
     * Extracts the registrable domain (eTLD+1) for [rawHost], returning `""` for invalid hosts,
     * IPs, bare TLDs (`com`), or bare public suffixes (`co.uk`, `github.io`).
     */
    fun registrableDomain(rawHost: String): String {
        val host = CbDomainMatcher.normalizeDomain(rawHost)
        if (host.isEmpty() || isIpOrLocalHost(host)) return ""
        if (host.contains('*') || host.contains("..") || host.any { it.isWhitespace() }) return ""
        val parts = host.split('.')
        if (parts.size < 2 || parts.any { it.isEmpty() || it.startsWith('-') || it.endsWith('-') }) {
            return ""
        }
        val last2 = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (last2 in MULTI_LABEL_PUBLIC_SUFFIXES) {
            if (parts.size < 3) "" else "${parts[parts.size - 3]}.$last2"
        } else {
            last2
        }
    }

    /**
     * Returns true iff a cookie scoped to [rawCookieDomain] is permitted to be sent when fetching
     * or downloading [targetUrlOrHost].
     */
    fun isCookieDomainAllowedForTarget(
        rawCookieDomain: String,
        targetUrlOrHost: String,
        includeSubdomains: Boolean = true,
    ): Boolean {
        val targetHost = CbDomainMatcher.normalizeDomain(targetUrlOrHost)
        val cookieDomain = rawCookieDomain.trim().lowercase(Locale.ROOT).trimStart('.').trimEnd('.')
        if (targetHost.isEmpty() || cookieDomain.isEmpty()) return false
        if (cookieDomain.contains('*') || cookieDomain.contains("..") || cookieDomain.contains('/') ||
            cookieDomain.any { it.isWhitespace() }
        ) {
            return false
        }

        if (isIpOrLocalHost(targetHost) || isIpOrLocalHost(cookieDomain)) {
            return targetHost == cookieDomain
        }

        val targetReg = registrableDomain(targetHost)
        val cookieReg = registrableDomain(cookieDomain)
        if (targetReg.isEmpty() || cookieReg.isEmpty()) return false

        val allowedRegs = allowedRegistrableDomainsForTarget(targetReg)
        if (cookieReg !in allowedRegs) return false

        // Exact host match is always valid within the allowed registrable set.
        if (cookieDomain == targetHost) return true

        // Same registrable domain (e.g. `.youtube.com` / `youtube.com` / `www.youtube.com` for `m.youtube.com`).
        if (cookieReg == targetReg) {
            if (targetHost.endsWith(".$cookieDomain")) {
                return includeSubdomains || cookieDomain == cookieReg
            }
            if (cookieDomain == cookieReg) return true
            val subLabel = cookieDomain.removeSuffix(".$cookieReg")
            return subLabel in COMMON_SITE_SUBDOMAINS
        }

        // Known first-party platform alias (e.g. `.youtube.com` / `.google.com` for `youtu.be`).
        if (cookieDomain == cookieReg) return true
        val aliasSubLabel = cookieDomain.removeSuffix(".$cookieReg")
        return aliasSubLabel in ALIAS_AUTH_SUBDOMAINS
    }

    /**
     * Filters a Netscape HTTP Cookie File string so ONLY valid, non-expired cookies belonging
     * to [targetUrl]'s website remain. Returns `""` when no matching cookies exist.
     */
    fun filterForUrl(
        rawNetscapeCookies: String?,
        targetUrl: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): String {
        if (rawNetscapeCookies.isNullOrBlank()) return ""
        val targetHost = CbDomainMatcher.normalizeDomain(targetUrl)
        if (targetHost.isEmpty()) return ""

        val seenKeys = HashSet<String>()
        val keptLines = ArrayList<String>()

        for (rawLine in rawNetscapeCookies.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val isHttpOnly = trimmed.startsWith("#HttpOnly_", ignoreCase = true)
            if (trimmed.startsWith("#") && !isHttpOnly) continue

            val body = if (isHttpOnly) trimmed.substring("#HttpOnly_".length) else trimmed
            val cols = body.split('\t')
            if (cols.size < 7) continue

            val rawDomain = cols[0].trim()
            val includeSubdomains = cols[1].trim().equals("TRUE", ignoreCase = true)
            val path = cols[2].trim().ifEmpty { "/" }
            val expiry = cols[4].trim().toLongOrNull() ?: 0L
            val name = cols[5].trim()
            val value = cols[6].trim()
            if (name.isEmpty()) continue
            if (value.equals("deleted", ignoreCase = true)) continue
            if (expiry > 0L && nowEpochSec > 0L && expiry < nowEpochSec) continue

            if (!isCookieDomainAllowedForTarget(rawDomain, targetHost, includeSubdomains)) {
                continue
            }

            val normDomain = rawDomain.lowercase(Locale.ROOT).trimStart('.').trimEnd('.')
            val dedupKey = "$normDomain\t$path\t$name"
            if (!seenKeys.add(dedupKey)) continue

            keptLines.add(trimmed)
        }

        if (keptLines.isEmpty()) return ""
        return buildString {
            append("# Netscape HTTP Cookie File\n")
            keptLines.forEach { line ->
                append(line).append('\n')
            }
        }
    }
}
