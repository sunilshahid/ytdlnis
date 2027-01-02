"use strict";

const NATIVE_APP = "ytdlnis_cb";
const MIN_DIRECT_VIDEO_BYTES = 512 * 1024; // 512 KiB
const MIN_DIRECT_AUDIO_BYTES = 128 * 1024; // 128 KiB
const MIN_XHR_DIRECT_VIDEO_BYTES = 4 * 1024 * 1024; // 4 MiB — filters MSE fMP4 0.5-2 MB chunks
const MIN_XHR_DIRECT_AUDIO_BYTES = 1024 * 1024; // 1 MiB
const MIN_MPEGTS_VIDEO_BYTES = 2 * 1024 * 1024; // 2 MiB
const MAX_TRACKED_MEDIA_PER_TAB = 24;
const MAX_INFLIGHT_REQS = 256;
const INFLIGHT_REQ_TTL_MS = 60 * 1000;
const MAX_RECENT_HEADERS_BY_URL = 64;
const MAX_CUSTOM_X_HEADERS = 12;
const MAX_CAPTURED_HEADERS_BYTES = 4096;
const MAX_MANIFEST_TEE_BYTES = 1024 * 1024; // 1 MiB in-RAM tee cap for HLS/DASH/Vimeo
const MAX_YT_PLAYER_TEE_BYTES = 4 * 1024 * 1024; // 4 MiB transient RAM cap for /youtubei/v1/player
const MAX_MANIFEST_IPC_BYTES = 512 * 1024;  // 512 KiB over native messaging
const PEEK_MAGIC_MAX_BYTES = 512;           // Split-chunk magic-byte accumulator
const MAX_MANIFEST_FILTERS = 12;
const MAX_AMBIGUOUS_FILTERS = 4;
const FILTER_SAFETY_TIMEOUT_MS = 20 * 1000;

const AD_OR_TRACKER_HINTS = [
  "doubleclick.net",
  "googlesyndication.com",
  "googleadservices.com",
  "google-analytics.com",
  "googletagmanager.com",
  "adservice.",
  "facebook.net",
  "scorecardresearch.com",
  "ima3",
  "vmap",
  "/vast",
  "moatads.com",
  "taboola.com",
  "outbrain.com"
];

const API_OR_TELEMETRY_PATH_HINTS = [
  "/api/",
  "/graphql",
  "/log",
  "/telemetry",
  "/events",
  "/beacon",
  "/analytics",
  "/metrics",
  ".json",
  ".js",
  ".css",
  ".svg",
  ".woff",
  ".woff2"
];

const STREAM_URL_HINTS = [
  "m3u",
  "mpd",
  "manifest",
  "playlist",
  "master",
  "stream",
  "hls",
  "dash",
  "video",
  "media",
  "chunk",
  "index"
];

const ALLOWED_REQUEST_HEADERS = new Set([
  "user-agent",
  "referer",
  "origin",
  "authorization",
  "accept",
  "accept-language",
  "sec-fetch-dest",
  "sec-fetch-mode",
  "sec-fetch-site"
]);

let port = null;
let reconnectTimer = null;
let deepStreamSniffing = true;
let activeManifestFilterCount = 0;
let activeAmbiguousFilterCount = 0;

const seenMediaByTab = new Map();
const adaptiveManifestTabs = new Set();
const recentMediaContextByUrl = new Map();
const inFlightHeaders = new Map(); // requestId -> { headers, topLevelUrl, cookieStoreId, createdAt }
const recentRequestHeadersByUrl = new Map(); // url -> { headers, topLevelUrl, cookieStoreId, createdAt }
const ytStateByTab = new Map();
const MAX_TRACKED_MEDIA_CONTEXTS = 64;

const MULTI_LABEL_PUBLIC_SUFFIXES = new Set([
  "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
  "com.au", "net.au", "org.au", "edu.au", "gov.au",
  "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
  "com.br", "net.br", "org.br", "gov.br",
  "com.pk", "net.pk", "org.pk", "edu.pk", "gov.pk",
  "co.in", "net.in", "org.in", "ac.in", "gov.in",
  "com.cn", "net.cn", "org.cn", "com.tw", "com.hk", "com.sg",
  "com.mx", "com.tr", "co.kr", "co.nz", "co.za", "co.il",
  "com.ar", "com.ua", "com.pl", "com.es", "co.id", "com.my",
  "com.ph", "com.vn", "com.th", "com.eg", "com.sa", "com.ng",
  "com.co", "com.pe", "com.ve", "com.ec", "com.uy", "com.bd", "com.np"
]);

function computeTopLevelSite(rawUrl) {
  if (!rawUrl || typeof rawUrl !== "string") return "";
  let parsed;
  try {
    parsed = new URL(rawUrl.trim());
  } catch (_) {
    return "";
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") return "";
  const host = (parsed.hostname || "").toLowerCase().replace(/\.+$/, "");
  if (!host) return "";
  // IPv6 literal, IPv4 address, or single-label host (e.g. localhost)
  if (host.includes(":") || /^[0-9.]+$/.test(host) || !host.includes(".")) {
    return parsed.protocol + "//" + host;
  }
  const labels = host.split(".").filter(Boolean);
  if (labels.length <= 2) {
    return parsed.protocol + "//" + labels.join(".");
  }
  const lastTwo = labels.slice(-2).join(".");
  const siteLabels = MULTI_LABEL_PUBLIC_SUFFIXES.has(lastTwo)
    ? labels.slice(-3)
    : labels.slice(-2);
  return parsed.protocol + "//" + siteLabels.join(".");
}

function resolveTopLevelUrl(details) {
  if (!details) return "";
  if (Array.isArray(details.frameAncestors) && details.frameAncestors.length > 0) {
    const top = details.frameAncestors[details.frameAncestors.length - 1];
    if (top && typeof top.url === "string" && top.url.startsWith("http")) {
      return top.url;
    }
  }
  return details.documentUrl || details.originUrl || "";
}

function sanitizeCapturedRequestHeaders(requestHeaders) {
  const out = {};
  if (!Array.isArray(requestHeaders)) return out;
  let totalBytes = 0;
  let xCount = 0;
  for (const h of requestHeaders) {
    if (!h || !h.name) continue;
    const rawName = String(h.name).trim();
    const lower = rawName.toLowerCase();
    // Never capture Cookie, Range, or conditional validators here — cookies stay strictly in dFPI API.
    if (lower === "cookie" || lower === "range" || lower === "if-none-match" || lower === "if-modified-since") {
      continue;
    }
    const isStandard = ALLOWED_REQUEST_HEADERS.has(lower);
    const isCustomX = !isStandard && lower.startsWith("x-") && xCount < MAX_CUSTOM_X_HEADERS;
    if (!isStandard && !isCustomX) continue;
    const val = String(h.value || "").replace(/[\r\n]+/g, " ").trim();
    if (!val) continue;
    const pairBytes = rawName.length + val.length + 4;
    if (totalBytes + pairBytes > MAX_CAPTURED_HEADERS_BYTES) continue;
    out[rawName] = val;
    totalBytes += pairBytes;
    if (isCustomX) xCount++;
  }
  return out;
}

function pruneInFlightHeaders(nowMs) {
  for (const [reqId, entry] of inFlightHeaders) {
    if (nowMs - entry.createdAt > INFLIGHT_REQ_TTL_MS) {
      inFlightHeaders.delete(reqId);
    }
  }
  while (inFlightHeaders.size >= MAX_INFLIGHT_REQS) {
    const oldest = inFlightHeaders.keys().next().value;
    if (!oldest) break;
    inFlightHeaders.delete(oldest);
  }
}

function recordRecentRequestHeaders(url, entry) {
  if (!url) return;
  if (recentRequestHeadersByUrl.has(url)) {
    recentRequestHeadersByUrl.delete(url);
  } else if (recentRequestHeadersByUrl.size >= MAX_RECENT_HEADERS_BY_URL) {
    const oldest = recentRequestHeadersByUrl.keys().next().value;
    if (oldest) recentRequestHeadersByUrl.delete(oldest);
  }
  recentRequestHeadersByUrl.set(url, entry);
}

function findCapturedUserAgent(targetUrl, topLevelUrl) {
  const byTarget = recentRequestHeadersByUrl.get(targetUrl);
  if (byTarget && byTarget.headers) {
    for (const [k, v] of Object.entries(byTarget.headers)) {
      if (k.toLowerCase() === "user-agent" && v) return v;
    }
  }
  if (topLevelUrl) {
    const byTop = recentRequestHeadersByUrl.get(topLevelUrl);
    if (byTop && byTop.headers) {
      for (const [k, v] of Object.entries(byTop.headers)) {
        if (k.toLowerCase() === "user-agent" && v) return v;
      }
    }
  }
  // Fallback to most recent captured UA for the same site
  const wantSite = computeTopLevelSite(topLevelUrl || targetUrl);
  if (wantSite) {
    const entries = Array.from(recentRequestHeadersByUrl.values()).reverse();
    for (const e of entries) {
      if (computeTopLevelSite(e.topLevelUrl) === wantSite && e.headers) {
        for (const [k, v] of Object.entries(e.headers)) {
          if (k.toLowerCase() === "user-agent" && v) return v;
        }
      }
    }
  }
  return "";
}

async function resolvePrivateStoreIdForContext(targetUrl, preferredStoreId) {
  const storeIds = await getPrivateStoreIds();
  if (preferredStoreId && storeIds.includes(preferredStoreId)) {
    return preferredStoreId;
  }
  const ctx = recentMediaContextByUrl.get(targetUrl);
  if (ctx && ctx.cookieStoreId && storeIds.includes(ctx.cookieStoreId)) {
    return ctx.cookieStoreId;
  }
  try {
    if (browser.tabs && typeof browser.tabs.query === "function") {
      const activeTabs = await browser.tabs.query({ active: true });
      for (const tab of activeTabs) {
        if (tab && tab.cookieStoreId && storeIds.includes(tab.cookieStoreId)) {
          return tab.cookieStoreId;
        }
      }
    }
  } catch (_) {}
  return storeIds[0] || "firefox-private";
}

function connectNativePort() {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  try {
    port = browser.runtime.connectNative(NATIVE_APP);
    port.onMessage.addListener(handleNativeMessage);
    port.onDisconnect.addListener(() => {
      port = null;
      if (!reconnectTimer) {
        reconnectTimer = setTimeout(connectNativePort, 400);
      }
    });
    port.postMessage({ type: "bridge_ready" });
  } catch (e) {
    port = null;
    if (!reconnectTimer) {
      reconnectTimer = setTimeout(connectNativePort, 1000);
    }
  }
}

function normalizeDomain(raw) {
  if (!raw || typeof raw !== "string") return "";
  let s = raw.trim().toLowerCase();
  try {
    if (s.includes("://")) {
      s = new URL(s).hostname.toLowerCase();
    } else {
      s = s.split("/")[0].split(":")[0];
    }
  } catch (_) {}
  return s.replace(/^\.+/, "").replace(/\.+$/, "");
}

function isFireproofDomain(candidate, allowedList) {
  const norm = normalizeDomain(candidate);
  if (!norm || !Array.isArray(allowedList) || allowedList.length === 0) return false;
  for (const rawAllowed of allowedList) {
    const allowed = normalizeDomain(rawAllowed);
    if (!allowed) continue;
    if (norm === allowed || norm.endsWith("." + allowed)) {
      return true;
    }
  }
  return false;
}

async function getPrivateStoreIds() {
  try {
    const stores = await browser.cookies.getAllCookieStores();
    const priv = stores.map((s) => s.id).filter((id) => id.includes("private"));
    return priv.length > 0 ? priv : ["firefox-private"];
  } catch (_) {
    return ["firefox-private"];
  }
}

function buildCookieUrl(cookie) {
  const scheme = cookie.secure ? "https://" : "http://";
  const host = (cookie.domain || "").replace(/^\.+/, "");
  const path = cookie.path && cookie.path.startsWith("/") ? cookie.path : "/";
  return scheme + host + path;
}

async function exportPrivateCookies() {
  const storeIds = await getPrivateStoreIds();
  const result = [];
  for (const storeId of storeIds) {
    try {
      // Include dFPI (Total Cookie Protection) partitioned cookies via `partitionKey: {}` (HIGH-13).
      const list = await browser.cookies.getAll({ storeId, partitionKey: {} });
      for (const c of list) {
        result.push({
          name: c.name || "",
          value: c.value || "",
          domain: c.domain || "",
          path: c.path || "/",
          expiresAtEpochSec: typeof c.expirationDate === "number" ? Math.floor(c.expirationDate) : null,
          secure: !!c.secure,
          httpOnly: !!c.httpOnly,
          sameSite: c.sameSite || "lax",
          firstPartyDomain: c.firstPartyDomain || "",
          partitionTopLevelSite: (c.partitionKey && c.partitionKey.topLevelSite) ? c.partitionKey.topLevelSite : ""
        });
      }
    } catch (_) {}
  }
  return result;
}

async function importPrivateCookies(cookies) {
  if (!Array.isArray(cookies) || cookies.length === 0) return 0;
  const storeIds = await getPrivateStoreIds();
  const targetStore = storeIds[0] || "firefox-private";
  let imported = 0;
  for (const c of cookies) {
    if (!c || !c.name || !c.domain) continue;
    try {
      const details = {
        storeId: targetStore,
        url: buildCookieUrl(c),
        name: c.name,
        value: c.value || "",
        path: c.path || "/",
        secure: !!c.secure,
        httpOnly: !!c.httpOnly
      };
      if (c.domain.startsWith(".")) {
        details.domain = c.domain;
      }
      if (typeof c.expiresAtEpochSec === "number" && c.expiresAtEpochSec > 0) {
        details.expirationDate = c.expiresAtEpochSec;
      }
      if (c.sameSite && ["no_restriction", "lax", "strict"].includes(c.sameSite)) {
        details.sameSite = c.sameSite;
      }
      if (c.firstPartyDomain) {
        details.firstPartyDomain = c.firstPartyDomain;
      }
      if (c.partitionTopLevelSite) {
        details.partitionKey = { topLevelSite: c.partitionTopLevelSite };
      }
      await browser.cookies.set(details);
      imported++;
    } catch (_) {}
  }
  return imported;
}

async function clearNonFireproofCookies(allowedDomains) {
  const storeIds = await getPrivateStoreIds();
  let removed = 0;
  for (const storeId of storeIds) {
    try {
      const list = await browser.cookies.getAll({ storeId, partitionKey: {} });
      for (const c of list) {
        const topLevel = (c.partitionKey && c.partitionKey.topLevelSite) ? c.partitionKey.topLevelSite : "";
        const keep = topLevel
          ? isFireproofDomain(topLevel, allowedDomains)
          : isFireproofDomain(c.domain || c.firstPartyDomain || "", allowedDomains);
        if (!keep) {
          const removeOpts = {
            storeId,
            url: buildCookieUrl(c),
            name: c.name
          };
          if (c.firstPartyDomain) removeOpts.firstPartyDomain = c.firstPartyDomain;
          if (c.partitionKey) removeOpts.partitionKey = c.partitionKey;
          try {
            await browser.cookies.remove(removeOpts);
            removed++;
          } catch (_) {}
        }
      }
    } catch (_) {}
  }
  return removed;
}

function sanitizeNetscapeField(raw) {
  return String(raw || "").replace(/[\r\n\t]+/g, "");
}

async function getCookieHeaderForUrl(targetUrl, topLevelUrl, preferredStoreId) {
  const targetSite = computeTopLevelSite(targetUrl);
  if (!targetUrl || !targetSite) return { cookieHeader: "", netscapeCookies: "", userAgent: "" };

  const mediaCtx = recentMediaContextByUrl.get(targetUrl);
  const pageSite =
    computeTopLevelSite(topLevelUrl) ||
    computeTopLevelSite(mediaCtx && mediaCtx.documentUrl ? mediaCtx.documentUrl : "") ||
    targetSite;
  const storeId = await resolvePrivateStoreIdForContext(targetUrl, preferredStoreId);
  const isSameSite = targetSite === pageSite;

  // Enforce Firefox Total Cookie Protection (dFPI) partition isolation:
  // Never pass `partitionKey: {}`, which merges cookies from unrelated top-level sites.
  // - Same-site context: unpartitioned first-party cookies + cookies partitioned under `pageSite`.
  // - Cross-site context (embedded CDN/iframe): strictly cookies partitioned under `pageSite` ONLY.
  const queries = isSameSite
    ? [
        { url: targetUrl, storeId },
        { url: targetUrl, storeId, partitionKey: { topLevelSite: pageSite } }
      ]
    : [
        { url: targetUrl, storeId, partitionKey: { topLevelSite: pageSite } }
      ];

  const byKey = new Map();
  for (const query of queries) {
    try {
      const list = await browser.cookies.getAll(query);
      for (const c of list) {
        const cleanName = sanitizeNetscapeField(c.name);
        const dom = sanitizeNetscapeField(c.domain);
        if (!cleanName || !dom) continue;
        const path = sanitizeNetscapeField(c.path && c.path.startsWith("/") ? c.path : "/");
        const dedupKey = dom.toLowerCase() + "\t" + path + "\t" + cleanName;
        byKey.set(dedupKey, {
          name: cleanName,
          value: sanitizeNetscapeField(c.value),
          domain: dom,
          path,
          secure: !!c.secure,
          expirationDate: c.expirationDate
        });
      }
    } catch (_) {}
  }

  const ordered = Array.from(byKey.values()).sort((a, b) => b.path.length - a.path.length);
  const pairs = [];
  const netscapeLines = ["# Netscape HTTP Cookie File"];
  const seenHeaderNames = new Set();
  for (const c of ordered) {
    if (!seenHeaderNames.has(c.name)) {
      seenHeaderNames.add(c.name);
      pairs.push(c.name + "=" + c.value);
    }
    const includeSub = c.domain.startsWith(".") ? "TRUE" : "FALSE";
    const secure = c.secure ? "TRUE" : "FALSE";
    const exp = typeof c.expirationDate === "number" && c.expirationDate > 0
      ? String(Math.floor(c.expirationDate))
      : "0";
    netscapeLines.push([c.domain, includeSub, c.path, secure, exp, c.name, c.value].join("\t"));
  }

  return {
    cookieHeader: pairs.join("; "),
    netscapeCookies: netscapeLines.length > 1 ? netscapeLines.join("\n") + "\n" : "",
    userAgent: findCapturedUserAgent(targetUrl, topLevelUrl || (mediaCtx ? mediaCtx.documentUrl : ""))
  };
}

async function handleNativeMessage(msg) {
  if (!msg || typeof msg !== "object" || !port) return;
  const reqId = msg.reqId || "";
  try {
    switch (msg.cmd) {
      case "export_cookies": {
        const cookies = await exportPrivateCookies();
        port.postMessage({ type: "response", reqId, ok: true, cookies });
        break;
      }
      case "import_cookies": {
        const count = await importPrivateCookies(msg.cookies || []);
        port.postMessage({ type: "response", reqId, ok: true, count });
        break;
      }
      case "clear_non_fireproof_cookies": {
        const removed = await clearNonFireproofCookies(msg.allowedDomains || []);
        port.postMessage({ type: "response", reqId, ok: true, removed });
        break;
      }
      case "get_cookies_for_url": {
        const res = await getCookieHeaderForUrl(
          msg.url || "",
          msg.topLevelUrl || "",
          msg.cookieStoreId || ""
        );
        port.postMessage({
          type: "response",
          reqId,
          ok: true,
          cookieHeader: res.cookieHeader,
          netscapeCookies: res.netscapeCookies,
          userAgent: res.userAgent || ""
        });
        break;
      }
      case "set_sniffer_config": {
        if (typeof msg.deepSniffing === "boolean") {
          deepStreamSniffing = msg.deepSniffing;
        }
        port.postMessage({ type: "response", reqId, ok: true, deepSniffing });
        break;
      }
      case "scan_dom_media": {
        let domData = null;
        try {
          if (browser.tabs && typeof browser.tabs.executeScript === "function") {
            let results = null;
            try {
              results = await browser.tabs.executeScript({ file: "dom_assist.js", allFrames: true });
            } catch (_) {
              results = await browser.tabs.executeScript({ file: "dom_assist.js" });
            }
            if (Array.isArray(results) && results.length > 0) {
              const valid = results.filter((r) => r && typeof r === "object");
              if (valid.length > 0) {
                const top = valid[0];
                const mergedElements = [];
                const seenSrc = new Set();
                const mergedRemoteConfigs = [];
                const seenRemote = new Set();
                let posterUrl = top.posterUrl || "";
                let mediaTitle = top.mediaTitle || "";
                for (let f = 0; f < valid.length; f++) {
                  const frame = valid[f];
                  if (!posterUrl && frame.posterUrl) posterUrl = frame.posterUrl;
                  if (!mediaTitle && frame.mediaTitle) mediaTitle = frame.mediaTitle;
                  const els = Array.isArray(frame.videoElements) ? frame.videoElements : [];
                  for (let j = 0; j < els.length && mergedElements.length < 32; j++) {
                    const el = els[j];
                    if (!el || typeof el !== "object") continue;
                    const src = typeof el.src === "string" ? el.src : "";
                    if (src) {
                      if (seenSrc.has(src)) continue;
                      seenSrc.add(src);
                    }
                    mergedElements.push(el);
                  }
                  const rc = Array.isArray(frame.remoteConfigUrls) ? frame.remoteConfigUrls : [];
                  for (let k = 0; k < rc.length && mergedRemoteConfigs.length < 4; k++) {
                    const u = rc[k];
                    if (typeof u === "string" && u.startsWith("http") && !seenRemote.has(u)) {
                      seenRemote.add(u);
                      mergedRemoteConfigs.push(u);
                    }
                  }
                }
                domData = {
                  pageUrl: top.pageUrl || "",
                  pageTitle: top.pageTitle || "",
                  ogTitle: top.ogTitle || "",
                  mediaTitle,
                  posterUrl,
                  videoElements: mergedElements,
                  remoteConfigUrls: mergedRemoteConfigs
                };
              }
            }
          }
          // On YouTube, also re-trigger catalog assist and re-emit any cached player catalog
          const pageUrl = (domData && domData.pageUrl) || "";
          if (pageUrl.toLowerCase().includes("youtube.com")) {
            let activeTabId = -1;
            try {
              if (browser.tabs && typeof browser.tabs.query === "function") {
                const activeTabs = await browser.tabs.query({ active: true });
                if (activeTabs && activeTabs[0] && typeof activeTabs[0].id === "number") {
                  activeTabId = activeTabs[0].id;
                }
              }
            } catch (_) {}
            const cached = activeTabId >= 0 ? ytStateByTab.get(String(activeTabId)) : null;
            const curVid = extractYoutubeVideoIdFromUrl(pageUrl);
            if (cached && cached.catalog && (!curVid || cached.videoId === curVid)) {
              forwardYoutubeCatalog(activeTabId, pageUrl, cached.catalog);
            }
            if (activeTabId >= 0 && browser.tabs && typeof browser.tabs.sendMessage === "function") {
              try {
                await browser.tabs.sendMessage(activeTabId, { cmd: "rescan_yt_catalog" });
              } catch (_) {
                try {
                  await browser.tabs.executeScript(activeTabId, { file: "yt_catalog_assist.js" });
                } catch (__) {}
              }
            }
          }
        } catch (_) {}
        port.postMessage({ type: "response", reqId, ok: domData !== null, data: domData });
        break;
      }
      case "clear_tab_media": {
        seenMediaByTab.clear();
        adaptiveManifestTabs.clear();
        port.postMessage({ type: "response", reqId, ok: true });
        break;
      }
      case "reset_media_cache": {
        seenMediaByTab.clear();
        adaptiveManifestTabs.clear();
        recentMediaContextByUrl.clear();
        inFlightHeaders.clear();
        recentRequestHeadersByUrl.clear();
        ytStateByTab.clear();
        port.postMessage({ type: "response", reqId, ok: true });
        break;
      }
      default:
        port.postMessage({ type: "response", reqId, ok: false, error: "unknown_cmd" });
    }
  } catch (e) {
    port.postMessage({ type: "response", reqId, ok: false, error: String(e) });
  }
}

function getHeaderValue(headers, targetName) {
  if (!Array.isArray(headers)) return "";
  const lower = targetName.toLowerCase();
  for (const h of headers) {
    if (h && h.name && h.name.toLowerCase() === lower) {
      return h.value || "";
    }
  }
  return "";
}

function parseContentRange(rawHeader) {
  if (!rawHeader || typeof rawHeader !== "string") {
    return { totalSize: -1, supportsRanges: false };
  }
  const m = /^bytes\s+(\d+)-(\d+)\/(\d+|\*)$/i.exec(rawHeader.trim());
  if (!m) return { totalSize: -1, supportsRanges: false };
  const total = m[3] === "*" ? -1 : parseInt(m[3], 10);
  return {
    totalSize: Number.isFinite(total) && total > 0 ? total : -1,
    supportsRanges: true
  };
}

function parseContentDisposition(rawHeader) {
  if (!rawHeader || typeof rawHeader !== "string") return "";
  // Prefer RFC 5987 filename*=UTF-8''...
  const starMatch = /filename\*\s*=\s*(?:UTF-8|utf-8)?'[^']*'([^;\r\n]+)/i.exec(rawHeader);
  if (starMatch && starMatch[1]) {
    try {
      return decodeURIComponent(starMatch[1].trim().replace(/^"|"$/g, ""));
    } catch (_) {
      return starMatch[1].trim().replace(/^"|"$/g, "");
    }
  }
  const quotedMatch = /filename\s*=\s*"([^"]+)"/i.exec(rawHeader);
  if (quotedMatch && quotedMatch[1]) return quotedMatch[1].trim();
  const bareMatch = /filename\s*=\s*([^;\r\n]+)/i.exec(rawHeader);
  if (bareMatch && bareMatch[1]) return bareMatch[1].trim();
  return "";
}

function isYoutubeVideoPlaybackUrl(url) {
  const lower = (url || "").toLowerCase();
  return lower.includes(".googlevideo.com/videoplayback");
}

function isAdOrTrackerUrl(lowerUrl) {
  for (const hint of AD_OR_TRACKER_HINTS) {
    if (lowerUrl.includes(hint)) return true;
  }
  return false;
}

function isRawTransportChunk(pathOnly) {
  return (
    pathOnly.endsWith(".ts") ||
    pathOnly.endsWith(".m4s") ||
    pathOnly.endsWith(".cmfv") ||
    pathOnly.endsWith(".cmfa") ||
    pathOnly.endsWith(".m4f") ||
    pathOnly.endsWith(".f4f")
  );
}

const PREVIEW_OR_AD_MEDIA_HINTS = [
  "mediabook",
  "/preview",
  "_preview",
  "-preview",
  "preview.",
  "/previews/",
  "/vpreview",
  "videopreview",
  "/thumb/",
  "/thumbs/",
  "/thumbnail",
  "flipbook",
  "/teaser",
  "/sprite",
  "/preroll",
  "/midroll",
  "/postroll",
  "/ad_video",
  "/ads/",
  "/advert",
  "/promo/"
];

function isPreviewOrAdMediaUrl(lowerUrl, pathOnly) {
  for (const hint of PREVIEW_OR_AD_MEDIA_HINTS) {
    if (pathOnly.includes(hint) || lowerUrl.includes(hint)) return true;
  }
  return false;
}

function isSegmentedMediaChunkUrl(lowerUrl, pathOnly, requestType, hasContentRange) {
  if (isRawTransportChunk(pathOnly)) return true;
  // Adaptive MSE / DASH / HLS fMP4 segment URL patterns
  if (
    pathOnly.includes("/chop/") ||
    pathOnly.includes("/parcel/") ||
    pathOnly.includes("/sep/video/") ||
    pathOnly.includes("/sep/audio/") ||
    pathOnly.includes("/range/avf/") ||
    pathOnly.includes("/range/avc/") ||
    pathOnly.includes("/segments/") ||
    pathOnly.includes("/chunks/") ||
    pathOnly.includes("/frag/")
  ) {
    return true;
  }
  // Matches seg-1-v1-a1.mp4, seg_001.mp4, chunk_04_720p.mp4, fragment-12.mp4, -frag12.mp4, _init.mp4, init.mp4, etc.
  if (
    /(?:^|[/_-])(?:seg|segment|chunk|frag|fragment|part|init)[-_.]?\d*(?:[-_.][a-z0-9]+)*\.(?:mp4|m4v|m4a|webm)$/i.test(pathOnly) ||
    /[-_]frag\d+/i.test(pathOnly) ||
    /(?:^|[/_-])init\.(?:mp4|m4v|m4a|m4s|webm)$/i.test(pathOnly) ||
    /(?:^|\/)[va][-_]?\d{2,}(?:[-_.][a-z0-9]+)*\.(?:mp4|m4v|m4a|webm)$/i.test(pathOnly) ||
    (pathOnly.includes("/dash/") && /[-_]\d+\.(?:mp4|m4v|m4a|webm)$/i.test(pathOnly))
  ) {
    return true;
  }
  // Sequential 4+ digit segment suffixes fetched over XHR (e.g. media_b2500000_0001.mp4)
  if (requestType === "xmlhttprequest" && /[_-]\d{4,}\.(?:mp4|m4v|m4a|webm)$/i.test(pathOnly)) {
    return true;
  }
  if (
    lowerUrl.includes("bytestart=") ||
    lowerUrl.includes("byteend=") ||
    /[?&]sq=\d+/.test(lowerUrl) ||
    (requestType === "xmlhttprequest" && (hasContentRange || /[?&]range=\d+-\d+/.test(lowerUrl)))
  ) {
    return true;
  }
  return false;
}

function isVimeoConfigUrl(lowerUrl) {
  return (
    (lowerUrl.includes("player.vimeo.com/video/") && lowerUrl.includes("/config")) ||
    (lowerUrl.includes("vimeo.com/") && lowerUrl.includes("/config"))
  );
}

function isVimeoPlaylistJsonUrl(lowerUrl) {
  const pathOnly = lowerUrl.split("?")[0].split("#")[0];
  if (!pathOnly.endsWith("/playlist.json") && !pathOnly.endsWith("/master.json")) {
    return pathOnly.includes("/v2/playlist/") && pathOnly.endsWith(".json");
  }
  return (
    lowerUrl.includes("vimeo") ||
    lowerUrl.includes("vimeocdn") ||
    lowerUrl.includes("akamaized.net") ||
    lowerUrl.includes("fastly.net") ||
    lowerUrl.includes("cloudfront.net") ||
    lowerUrl.includes("skyfire") ||
    lowerUrl.includes("akfire") ||
    lowerUrl.includes("vod-adaptive") ||
    lowerUrl.includes("/v2/playlist/") ||
    lowerUrl.includes("/av/primary/") ||
    lowerUrl.includes("/sep/video/")
  );
}

function isYoutubePlayerApiUrl(lowerUrl) {
  if (
    lowerUrl.includes("youtube.com/youtubei/v1/player") ||
    lowerUrl.includes("youtubei.googleapis.com/youtubei/v1/player")
  ) {
    return true;
  }
  // Mobile YouTube SPA partial page navigation JSON response
  if (
    lowerUrl.includes("youtube.com/watch") &&
    /[?&]pbj=1(?:&|$)/.test(lowerUrl)
  ) {
    return true;
  }
  return false;
}

const GENERIC_MEDIA_JSON_HINTS = [
  "get_media",
  "media_def",
  "mediadef",
  "video_info",
  "videoinfo",
  "stream_info",
  "playinfo",
  "video_config",
  "player_config",
  "player/config",
  "embed/config",
  "get_video",
  "/media/",
  "/sources",
  "/formats",
  "/streams",
  "playlist.json",
  "master.json"
];

const GENERIC_MEDIA_JSON_EXCLUDE_HINTS = [
  "youtube.com",
  "googlevideo.com",
  "analytics",
  "telemetry",
  "beacon",
  "metrics",
  "comments",
  "suggest",
  "autocomplete",
  "/log"
];

function isGenericMediaConfigJsonUrl(lowerUrl) {
  for (const ex of GENERIC_MEDIA_JSON_EXCLUDE_HINTS) {
    if (lowerUrl.includes(ex)) return false;
  }
  for (const hint of GENERIC_MEDIA_JSON_HINTS) {
    if (lowerUrl.includes(hint)) return true;
  }
  return false;
}

function parseQualityHeightHint(raw) {
  if (typeof raw === "number" && Number.isFinite(raw)) {
    const h = Math.round(raw);
    return h >= 144 && h <= 4320 ? h : 0;
  }
  if (Array.isArray(raw) && raw.length > 0) {
    for (let i = 0; i < raw.length; i++) {
      const h = parseQualityHeightHint(raw[i]);
      if (h > 0) return h;
    }
    return 0;
  }
  if (typeof raw === "string") {
    const m = /(4320|2880|2160|1440|1080|720|540|480|360|240|144)/.exec(raw);
    if (m) return parseInt(m[1], 10) || 0;
  }
  return 0;
}

function extractGenericMediaEntries(node, depth, results, seenUrls) {
  if (!node || depth > 5 || results.length >= 24) return;
  if (Array.isArray(node)) {
    for (let i = 0; i < node.length && results.length < 24; i++) {
      extractGenericMediaEntries(node[i], depth + 1, results, seenUrls);
    }
    return;
  }
  if (typeof node !== "object") return;

  const urlKeys = [
    "videoUrl", "video_url", "hlsUrl", "hls_url", "dashUrl", "dash_url",
    "mp4Url", "mp4_url", "avc_url", "streamUrl", "stream_url",
    "manifestUrl", "manifest_url", "src", "file", "url"
  ];
  let foundUrl = "";
  for (const k of urlKeys) {
    const v = node[k];
    if (typeof v === "string" && (v.startsWith("http://") || v.startsWith("https://"))) {
      foundUrl = v;
      break;
    }
  }

  if (foundUrl && !seenUrls.has(foundUrl)) {
    const lowerUrl = foundUrl.toLowerCase();
    const pathOnly = lowerUrl.split("?")[0].split("#")[0];
    if (
      !isAdOrTrackerUrl(lowerUrl) &&
      !isPreviewOrAdMediaUrl(lowerUrl, pathOnly) &&
      !isSegmentedMediaChunkUrl(lowerUrl, pathOnly, "xmlhttprequest")
    ) {
      const fmt = String(node.format || node.type || "").toLowerCase();
      let kind = "";
      let isManifest = false;
      if (pathOnly.endsWith(".m3u8") || lowerUrl.includes(".m3u8?") || fmt === "hls") {
        kind = "HLS";
        isManifest = true;
      } else if (
        pathOnly.endsWith(".mpd") ||
        lowerUrl.includes(".mpd?") ||
        pathOnly.endsWith("/playlist.json") ||
        pathOnly.endsWith("/master.json") ||
        fmt === "dash"
      ) {
        kind = "DASH";
        isManifest = true;
      } else if (/\.(mp4|m4v|webm|mkv|mov)$/i.test(pathOnly) || fmt === "mp4" || fmt === "video/mp4") {
        kind = "VIDEO";
        isManifest = false;
      }
      if (kind) {
        const qualityHeight =
          parseQualityHeightHint(node.height) ||
          parseQualityHeightHint(node.quality) ||
          parseQualityHeightHint(node.label) ||
          parseQualityHeightHint(node.res) ||
          parseQualityHeightHint(node.resolution) ||
          parseQualityHeightHint(foundUrl);
        seenUrls.add(foundUrl);
        results.push({ url: foundUrl, kind, isManifest, qualityHeight });
      }
    }
  }

  const keys = Object.keys(node);
  for (let i = 0; i < keys.length && results.length < 24; i++) {
    const val = node[keys[i]];
    if (val && typeof val === "object") {
      extractGenericMediaEntries(val, depth + 1, results, seenUrls);
    }
  }
}

function attachGenericMediaJsonFilter(details, meta) {
  if (activeManifestFilterCount >= MAX_MANIFEST_FILTERS) return false;
  if (typeof browser.webRequest.filterResponseData !== "function") return false;
  if (meta.rawContentLength > 512 * 1024) return false;

  let filter;
  try {
    filter = browser.webRequest.filterResponseData(details.requestId);
  } catch (_) {
    return false;
  }

  activeManifestFilterCount++;
  let finished = false;
  let chunks = [];
  let totalBytes = 0;
  let overflowed = false;
  const maxBytes = 512 * 1024;
  let safetyTimer = null;

  const release = () => {
    if (!finished) {
      finished = true;
      if (safetyTimer) { clearTimeout(safetyTimer); safetyTimer = null; }
      activeManifestFilterCount = Math.max(0, activeManifestFilterCount - 1);
      chunks = [];
    }
  };
  safetyTimer = setTimeout(release, FILTER_SAFETY_TIMEOUT_MS);

  filter.ondata = (event) => {
    try {
      filter.write(event.data);
      if (!overflowed) {
        const copy = new Uint8Array(event.data.slice(0));
        if (totalBytes + copy.length > maxBytes) {
          overflowed = true;
          release();
          filter.disconnect();
        } else {
          chunks.push(copy);
          totalBytes += copy.length;
        }
      }
    } catch (_) {
      release();
      try { filter.disconnect(); } catch (__) {}
    }
  };

  filter.onstop = () => {
    try {
      filter.close();
      if (!overflowed && totalBytes > 0) {
        const text = new TextDecoder("utf-8", { fatal: false }).decode(concatUint8Arrays(chunks, totalBytes));
        const parsed = JSON.parse(text);
        const entries = [];
        extractGenericMediaEntries(parsed, 0, entries, new Set());
        for (const entry of entries) {
          emitDetectedMedia(
            Object.assign({}, details, { url: entry.url }),
            { kind: entry.kind, isManifest: entry.isManifest },
            Object.assign({}, meta, {
              contentType: entry.kind === "HLS"
                ? "application/vnd.apple.mpegurl"
                : entry.kind === "DASH"
                  ? "application/dash+xml"
                  : "video/mp4",
              totalSize: 0,
              qualityHint: entry.qualityHeight || 0
            }),
            ""
          );
        }
      }
    } catch (_) {} finally {
      release();
    }
  };

  filter.onerror = () => {
    release();
    try { filter.disconnect(); } catch (_) {}
  };

  return true;
}

function classifyMediaStream(url, contentType, totalSize, requestType, hasAttachmentDisposition, hasContentRange, tabHasAdaptiveManifest) {
  const lowerUrl = (url || "").toLowerCase();
  const pathOnly = lowerUrl.split("?")[0].split("#")[0];
  const lowerCt = (contentType || "").toLowerCase().split(";")[0].trim();

  if (isYoutubeVideoPlaybackUrl(lowerUrl)) return null;
  if (isSegmentedMediaChunkUrl(lowerUrl, pathOnly, requestType, !!hasContentRange)) return null;
  if (isAdOrTrackerUrl(lowerUrl)) return null;
  if (isPreviewOrAdMediaUrl(lowerUrl, pathOnly)) return null;

  // HLS manifests
  if (
    lowerCt === "application/vnd.apple.mpegurl" ||
    lowerCt === "application/x-mpegurl" ||
    lowerCt === "audio/mpegurl" ||
    lowerCt === "audio/x-mpegurl" ||
    pathOnly.endsWith(".m3u8") ||
    pathOnly.endsWith(".m3u") ||
    lowerUrl.includes(".m3u8?")
  ) {
    return { kind: "HLS", isManifest: true };
  }

  // DASH manifests
  if (
    lowerCt === "application/dash+xml" ||
    pathOnly.endsWith(".mpd") ||
    lowerUrl.includes(".mpd?")
  ) {
    return { kind: "DASH", isManifest: true };
  }

  // Suppress XHR MSE video/audio chunks completely once the tab has an active adaptive manifest
  // (real progressive <video src="..."> uses requestType === "media", not "xmlhttprequest").
  if (tabHasAdaptiveManifest && requestType === "xmlhttprequest" && !hasAttachmentDisposition) {
    return null;
  }

  // Direct progressive video (Video & Audio scope only)
  const isVideoMime =
    lowerCt === "video/mp4" ||
    lowerCt === "video/webm" ||
    lowerCt === "video/x-matroska" ||
    lowerCt === "video/quicktime" ||
    lowerCt === "video/x-flv" ||
    lowerCt === "video/3gpp" ||
    lowerCt === "video/ogg";
  const isVideoOctetExt =
    (lowerCt === "application/octet-stream" || lowerCt === "") &&
    /\.(mp4|m4v|webm|mkv|mov|flv)$/i.test(pathOnly);

  if (isVideoMime || isVideoOctetExt) {
    // HTML5 <video src="..."> uses requestType === "media"; XHR video/mp4 under 4 MiB is almost
    // always an MSE fMP4 chunk unless explicitly served as an attachment.
    if (requestType === "xmlhttprequest" && !hasAttachmentDisposition) {
      if (totalSize > 0 && totalSize < MIN_XHR_DIRECT_VIDEO_BYTES) {
        return null;
      }
      if (totalSize <= 0) {
        return null;
      }
    }
    if (totalSize >= MIN_DIRECT_VIDEO_BYTES || totalSize <= 0) {
      return { kind: "VIDEO", isManifest: false };
    }
    return null;
  }

  if (lowerCt === "video/mp2t" && totalSize >= MIN_MPEGTS_VIDEO_BYTES) {
    return { kind: "VIDEO", isManifest: false };
  }

  // Direct audio streams
  const isAudioMime =
    lowerCt === "audio/mp4" ||
    lowerCt === "audio/aac" ||
    lowerCt === "audio/mpeg" ||
    lowerCt === "audio/webm" ||
    lowerCt === "audio/ogg" ||
    lowerCt === "audio/opus" ||
    lowerCt === "audio/flac" ||
    lowerCt === "audio/wav" ||
    lowerCt === "audio/x-m4a";
  if (isAudioMime) {
    if (requestType === "xmlhttprequest" && !hasAttachmentDisposition) {
      if (totalSize <= 0 || totalSize < MIN_XHR_DIRECT_AUDIO_BYTES) {
        return null;
      }
    }
    if (
      totalSize >= MIN_DIRECT_AUDIO_BYTES ||
      (totalSize <= 0 && requestType === "media")
    ) {
      return { kind: "AUDIO", isManifest: false };
    }
  }

  return null;
}

function shouldMagicSniffAmbiguous(details, contentType, contentLength) {
  if (!deepStreamSniffing) return false;
  if (activeAmbiguousFilterCount >= MAX_AMBIGUOUS_FILTERS) return false;
  if (typeof browser.webRequest.filterResponseData !== "function") return false;
  if (details.type !== "xmlhttprequest" && details.type !== "media") return false;

  const lowerUrl = (details.url || "").toLowerCase();
  const pathOnly = lowerUrl.split("?")[0].split("#")[0];
  if (
    isYoutubeVideoPlaybackUrl(lowerUrl) ||
    isAdOrTrackerUrl(lowerUrl) ||
    isPreviewOrAdMediaUrl(lowerUrl, pathOnly) ||
    isSegmentedMediaChunkUrl(lowerUrl, pathOnly, details.type)
  ) {
    return false;
  }

  const lowerCt = (contentType || "").toLowerCase().split(";")[0].trim();
  // Only ambiguous content types qualify
  const isAmbiguousCt =
    lowerCt === "" ||
    lowerCt === "text/plain" ||
    lowerCt === "application/octet-stream" ||
    lowerCt === "binary/octet-stream";
  if (!isAmbiguousCt) return false;

  if (contentLength > 0 && contentLength < 64) return false;

  // Skip common API/telemetry endpoints unless URL explicitly carries a media/manifest hint
  let looksLikeApi = false;
  for (const hint of API_OR_TELEMETRY_PATH_HINTS) {
    if (pathOnly.includes(hint)) {
      looksLikeApi = true;
      break;
    }
  }
  if (looksLikeApi) {
    let hasMediaHint = false;
    for (const hint of STREAM_URL_HINTS) {
      if (lowerUrl.includes(hint)) {
        hasMediaHint = true;
        break;
      }
    }
    if (!hasMediaHint) return false;
  }

  return true;
}

function detectMagicFromBytes(bytes) {
  if (!bytes || bytes.length < 4) return null;
  // WebM / MKV EBML header: 0x1A 0x45 0xDF 0xA3
  if (bytes[0] === 0x1a && bytes[1] === 0x45 && bytes[2] === 0xdf && bytes[3] === 0xa3) {
    return { kind: "VIDEO", isManifest: false };
  }
  // FLV header: "FLV\x01"
  if (bytes[0] === 0x46 && bytes[1] === 0x4c && bytes[2] === 0x56 && bytes[3] === 0x01) {
    return { kind: "VIDEO", isManifest: false };
  }
  // MP4 / ISO BMFF: bytes 4..7 == "ftyp"
  if (
    bytes.length >= 12 &&
    bytes[4] === 0x66 &&
    bytes[5] === 0x74 &&
    bytes[6] === 0x79 &&
    bytes[7] === 0x70
  ) {
    return { kind: "VIDEO", isManifest: false };
  }
  // Text manifests (#EXTM3U or <MPD after optional BOM / <?xml prolog)
  let text = "";
  try {
    text = new TextDecoder("utf-8", { fatal: false }).decode(bytes);
  } catch (_) {
    return null;
  }
  const trimmed = text.replace(/^\uFEFF/, "").trimStart();
  if (trimmed.startsWith("#EXTM3U")) {
    return { kind: "HLS", isManifest: true };
  }
  if (trimmed.includes("<MPD") && (trimmed.startsWith("<MPD") || trimmed.startsWith("<?xml"))) {
    return { kind: "DASH", isManifest: true };
  }
  if (
    trimmed.startsWith("{") &&
    trimmed.includes("\"clip_id\"") &&
    (trimmed.includes("\"video\"") || trimmed.includes("\"audio\"") || trimmed.includes("\"base_url\""))
  ) {
    return { kind: "DASH", isManifest: true };
  }
  return null;
}

function concatUint8Arrays(chunks, totalLen) {
  const out = new Uint8Array(totalLen);
  let offset = 0;
  for (const c of chunks) {
    out.set(c, offset);
    offset += c.length;
  }
  return out;
}

function emitDetectedMedia(details, match, meta, manifestBody) {
  if (!port) return;
  const tabKey = String(details.tabId);
  if (match && (match.isManifest || match.kind === "HLS" || match.kind === "DASH")) {
    adaptiveManifestTabs.add(tabKey);
  }
  let tabSet = seenMediaByTab.get(tabKey);
  if (!tabSet) {
    tabSet = new Set();
    seenMediaByTab.set(tabKey, tabSet);
  }
  const dedupKey = details.url + (manifestBody ? "#body" : "");
  if (tabSet.has(dedupKey)) return;
  if (!manifestBody && tabSet.has(details.url + "#body")) return;
  if (tabSet.size >= MAX_TRACKED_MEDIA_PER_TAB) {
    const oldest = tabSet.values().next().value;
    if (oldest) tabSet.delete(oldest);
  }
  tabSet.add(dedupKey);

  const topLevelUrl = meta.topLevelUrl || resolveTopLevelUrl(details);
  const privateStoreId =
    (meta.cookieStoreId && meta.cookieStoreId.includes("private"))
      ? meta.cookieStoreId
      : (details.cookieStoreId && details.cookieStoreId.includes("private") ? details.cookieStoreId : "");

  if (recentMediaContextByUrl.size >= MAX_TRACKED_MEDIA_CONTEXTS) {
    const oldestUrl = recentMediaContextByUrl.keys().next().value;
    if (oldestUrl) recentMediaContextByUrl.delete(oldestUrl);
  }
  recentMediaContextByUrl.set(details.url, {
    cookieStoreId: privateStoreId,
    documentUrl: topLevelUrl
  });

  const payload = {
    type: "media_detected",
    url: details.url,
    kind: match.kind,
    isManifest: !!match.isManifest,
    contentType: meta.contentType || "",
    contentLength: meta.totalSize > 0 ? meta.totalSize : 0,
    documentUrl: details.documentUrl || details.originUrl || "",
    topLevelUrl,
    cookieStoreId: privateStoreId,
    headers: meta.requestHeaders || {},
    etag: meta.etag || "",
    lastModified: meta.lastModified || "",
    supportsRanges: !!meta.supportsRanges,
    suggestedFilename: meta.suggestedFilename || "",
    qualityHint: Number(meta.qualityHint) || 0
  };
  if (manifestBody && manifestBody.length <= MAX_MANIFEST_IPC_BYTES) {
    payload.manifestBody = manifestBody;
  }

  try {
    port.postMessage(payload);
  } catch (_) {}
}

function attachPassiveManifestFilter(details, match, meta) {
  if (!deepStreamSniffing) return false;
  if (activeManifestFilterCount >= MAX_MANIFEST_FILTERS) return false;
  if (typeof browser.webRequest.filterResponseData !== "function") return false;
  if (meta.rawContentLength > 2 * 1024 * 1024) return false;

  let filter;
  try {
    filter = browser.webRequest.filterResponseData(details.requestId);
  } catch (_) {
    return false;
  }

  activeManifestFilterCount++;
  let finished = false;
  let chunks = [];
  let totalBytes = 0;
  let overflowed = false;
  let safetyTimer = null;

  function releaseCounter() {
    if (!finished) {
      finished = true;
      if (safetyTimer) { clearTimeout(safetyTimer); safetyTimer = null; }
      activeManifestFilterCount = Math.max(0, activeManifestFilterCount - 1);
      chunks = [];
    }
  }
  safetyTimer = setTimeout(releaseCounter, FILTER_SAFETY_TIMEOUT_MS);

  filter.ondata = (event) => {
    try {
      // ALWAYS pass bytes untouched to GeckoView FIRST so playback can never stall.
      filter.write(event.data);
      if (!overflowed) {
        const copy = new Uint8Array(event.data.slice(0));
        if (totalBytes + copy.length > MAX_MANIFEST_TEE_BYTES) {
          overflowed = true;
          chunks = [];
          releaseCounter();
          filter.disconnect();
        } else {
          chunks.push(copy);
          totalBytes += copy.length;
        }
      }
    } catch (_) {
      releaseCounter();
      try { filter.disconnect(); } catch (__) {}
    }
  };

  filter.onstop = () => {
    let bodyText = "";
    try {
      filter.close();
      if (!overflowed && totalBytes > 0) {
        const merged = concatUint8Arrays(chunks, totalBytes);
        const decoded = new TextDecoder("utf-8", { fatal: false }).decode(merged);
        const trimmed = decoded.replace(/^\uFEFF/, "").trimStart();
        if (
          (match.kind === "HLS" && trimmed.startsWith("#EXTM3U")) ||
          (match.kind === "DASH" && trimmed.includes("<MPD"))
        ) {
          bodyText = decoded;
        }
      }
    } catch (_) {} finally {
      releaseCounter();
    }
    emitDetectedMedia(details, match, meta, bodyText);
  };

  filter.onerror = () => {
    releaseCounter();
    try { filter.disconnect(); } catch (_) {}
    emitDetectedMedia(details, match, meta, "");
  };

  return true;
}

function emitVimeoConfigStreams(details, meta, parsed) {
  if (!parsed || typeof parsed !== "object") return;
  const req = parsed.request;
  const files = (req && req.files) || parsed.files || (parsed.player && parsed.player.files);
  if (!files || typeof files !== "object") return;
  const title = (parsed.video && typeof parsed.video.title === "string") ? parsed.video.title.trim() : "";

  const baseMeta = Object.assign({}, meta, {
    suggestedFilename: title || meta.suggestedFilename || ""
  });

  // 1. Prefer Vimeo HLS master playlist (.m3u8)
  const hls = files.hls;
  if (hls && hls.cdns && typeof hls.cdns === "object") {
    const preferredKey = hls.default_cdn && hls.cdns[hls.default_cdn] ? hls.default_cdn : Object.keys(hls.cdns)[0];
    const cdn = preferredKey ? hls.cdns[preferredKey] : null;
    const hlsUrl = cdn && (cdn.url || cdn.avc_url);
    if (typeof hlsUrl === "string" && hlsUrl.startsWith("http")) {
      emitDetectedMedia(
        Object.assign({}, details, { url: hlsUrl }),
        { kind: "HLS", isManifest: true },
        Object.assign({}, baseMeta, { contentType: "application/vnd.apple.mpegurl", totalSize: 0 }),
        ""
      );
    }
  }

  // 2. Vimeo DASH (.mpd / playlist.json)
  const dash = files.dash;
  if (dash && dash.cdns && typeof dash.cdns === "object") {
    const preferredKey = dash.default_cdn && dash.cdns[dash.default_cdn] ? dash.default_cdn : Object.keys(dash.cdns)[0];
    const cdn = preferredKey ? dash.cdns[preferredKey] : null;
    const dashUrl = cdn && (cdn.url || cdn.avc_url);
    if (typeof dashUrl === "string" && dashUrl.startsWith("http")) {
      emitDetectedMedia(
        Object.assign({}, details, { url: dashUrl }),
        { kind: "DASH", isManifest: true },
        Object.assign({}, baseMeta, { contentType: "application/dash+xml", totalSize: 0 }),
        ""
      );
    }
  }

  // 3. Direct progressive MP4s if provided by Vimeo config
  if (Array.isArray(files.progressive)) {
    for (const prog of files.progressive.slice(0, 6)) {
      if (!prog || typeof prog.url !== "string" || !prog.url.startsWith("http")) continue;
      emitDetectedMedia(
        Object.assign({}, details, { url: prog.url }),
        { kind: "VIDEO", isManifest: false },
        Object.assign({}, baseMeta, {
          contentType: prog.mime || "video/mp4",
          totalSize: 0,
          qualityHint: parseQualityHeightHint(prog.height || prog.quality)
        }),
        ""
      );
    }
  }
}

function attachVimeoJsonFilter(details, meta, isConfig) {
  if (activeManifestFilterCount >= MAX_MANIFEST_FILTERS) return false;
  if (typeof browser.webRequest.filterResponseData !== "function") return false;
  if (meta.rawContentLength > 2 * 1024 * 1024) return false;

  let filter;
  try {
    filter = browser.webRequest.filterResponseData(details.requestId);
  } catch (_) {
    return false;
  }

  activeManifestFilterCount++;
  let finished = false;
  let chunks = [];
  let totalBytes = 0;
  let overflowed = false;
  let safetyTimer = null;

  const release = () => {
    if (!finished) {
      finished = true;
      if (safetyTimer) { clearTimeout(safetyTimer); safetyTimer = null; }
      activeManifestFilterCount = Math.max(0, activeManifestFilterCount - 1);
      chunks = [];
    }
  };
  safetyTimer = setTimeout(release, FILTER_SAFETY_TIMEOUT_MS);

  filter.ondata = (event) => {
    try {
      filter.write(event.data);
      if (!overflowed) {
        const copy = new Uint8Array(event.data.slice(0));
        if (totalBytes + copy.length > MAX_MANIFEST_TEE_BYTES) {
          overflowed = true;
          release();
          filter.disconnect();
        } else {
          chunks.push(copy);
          totalBytes += copy.length;
        }
      }
    } catch (_) {
      release();
      try { filter.disconnect(); } catch (__) {}
    }
  };

  filter.onstop = () => {
    try {
      filter.close();
      if (!overflowed && totalBytes > 0) {
        const text = new TextDecoder("utf-8", { fatal: false }).decode(concatUint8Arrays(chunks, totalBytes));
        const parsed = JSON.parse(text);
        if (isConfig) {
          emitVimeoConfigStreams(details, meta, parsed);
        } else if (
          parsed &&
          typeof parsed === "object" &&
          (Array.isArray(parsed.video) || Array.isArray(parsed.audio)) &&
          (parsed.clip_id || parsed.base_url !== undefined)
        ) {
          const bodyForIpc = text.length <= MAX_MANIFEST_IPC_BYTES ? text : "";
          emitDetectedMedia(
            details,
            { kind: "DASH", isManifest: true },
            Object.assign({}, meta, { contentType: "application/vnd.vimeo.playlist+json", totalSize: 0 }),
            bodyForIpc
          );
        }
      } else if (!isConfig && overflowed) {
        emitDetectedMedia(
          details,
          { kind: "DASH", isManifest: true },
          Object.assign({}, meta, { contentType: "application/vnd.vimeo.playlist+json", totalSize: 0 }),
          ""
        );
      }
    } catch (_) {} finally {
      release();
    }
  };

  filter.onerror = () => {
    release();
    try { filter.disconnect(); } catch (_) {}
    if (!isConfig) {
      emitDetectedMedia(
        details,
        { kind: "DASH", isManifest: true },
        Object.assign({}, meta, { contentType: "application/vnd.vimeo.playlist+json", totalSize: 0 }),
        ""
      );
    }
  };

  return true;
}

function attachAmbiguousMagicFilter(details, meta) {
  let filter;
  try {
    filter = browser.webRequest.filterResponseData(details.requestId);
  } catch (_) {
    return;
  }

  activeAmbiguousFilterCount++;
  let finished = false;
  let peekChunks = [];
  let peekBytes = 0;
  let manifestChunks = [];
  let manifestBytes = 0;
  let promotedMatch = null;
  let overflowed = false;
  let safetyTimer = null;

  function releaseCounter() {
    if (!finished) {
      finished = true;
      if (safetyTimer) { clearTimeout(safetyTimer); safetyTimer = null; }
      activeAmbiguousFilterCount = Math.max(0, activeAmbiguousFilterCount - 1);
      peekChunks = [];
      manifestChunks = [];
    }
  }
  safetyTimer = setTimeout(releaseCounter, FILTER_SAFETY_TIMEOUT_MS);

  filter.ondata = (event) => {
    try {
      // ALWAYS forward untouched bytes to GeckoView FIRST.
      filter.write(event.data);
      const copy = new Uint8Array(event.data.slice(0));

      if (!promotedMatch) {
        peekChunks.push(copy);
        peekBytes += copy.length;
        const sample = concatUint8Arrays(peekChunks, Math.min(peekBytes, PEEK_MAGIC_MAX_BYTES));
        const detected = detectMagicFromBytes(sample);
        if (detected) {
          promotedMatch = detected;
          if (!detected.isManifest) {
            releaseCounter();
            filter.disconnect();
            const minBytes = details.type === "xmlhttprequest"
              ? MIN_XHR_DIRECT_VIDEO_BYTES
              : MIN_DIRECT_VIDEO_BYTES;
            if (meta.totalSize <= 0 || meta.totalSize >= minBytes) {
              emitDetectedMedia(details, detected, meta, "");
            }
            return;
          }
          // Promoted to HLS/DASH manifest: keep teeing accumulated chunks until onstop
          if (peekBytes <= MAX_MANIFEST_TEE_BYTES) {
            manifestChunks = peekChunks;
            manifestBytes = peekBytes;
          } else {
            overflowed = true;
            releaseCounter();
            filter.disconnect();
            emitDetectedMedia(details, detected, meta, "");
          }
          peekChunks = [];
        } else if (peekBytes >= PEEK_MAGIC_MAX_BYTES) {
          // Not media — detach immediately so zero further JS callbacks run for this response.
          releaseCounter();
          filter.disconnect();
        }
      } else if (promotedMatch.isManifest && !overflowed) {
        if (manifestBytes + copy.length > MAX_MANIFEST_TEE_BYTES) {
          overflowed = true;
          const m = promotedMatch;
          releaseCounter();
          filter.disconnect();
          emitDetectedMedia(details, m, meta, "");
        } else {
          manifestChunks.push(copy);
          manifestBytes += copy.length;
        }
      }
    } catch (_) {
      releaseCounter();
      try { filter.disconnect(); } catch (__) {}
    }
  };

  filter.onstop = () => {
    let bodyText = "";
    let finalMatch = promotedMatch;
    try {
      filter.close();
      if (!finalMatch && peekBytes > 0) {
        const sample = concatUint8Arrays(peekChunks, Math.min(peekBytes, PEEK_MAGIC_MAX_BYTES));
        finalMatch = detectMagicFromBytes(sample);
        if (finalMatch && finalMatch.isManifest && peekBytes <= MAX_MANIFEST_TEE_BYTES) {
          manifestChunks = peekChunks;
          manifestBytes = peekBytes;
        }
      }
      if (finalMatch && finalMatch.isManifest && !overflowed && manifestBytes > 0) {
        bodyText = new TextDecoder("utf-8", { fatal: false }).decode(
          concatUint8Arrays(manifestChunks, manifestBytes)
        );
      }
    } catch (_) {} finally {
      releaseCounter();
    }
    if (finalMatch) {
      emitDetectedMedia(details, finalMatch, meta, bodyText);
    }
  };

  filter.onerror = () => {
    releaseCounter();
    try { filter.disconnect(); } catch (_) {}
  };
}

// Stage A — Passive request header capture (never blocks or alters requests)
browser.webRequest.onSendHeaders.addListener(
  (details) => {
    if (!details || !details.requestId || !details.url || !details.url.startsWith("http")) return;
    const now = Date.now();
    pruneInFlightHeaders(now);
    const entry = {
      headers: sanitizeCapturedRequestHeaders(details.requestHeaders),
      topLevelUrl: resolveTopLevelUrl(details),
      cookieStoreId: details.cookieStoreId || "",
      createdAt: now
    };
    inFlightHeaders.set(details.requestId, entry);
    if (details.type === "main_frame" || details.type === "media" || details.type === "xmlhttprequest") {
      recordRecentRequestHeaders(details.url, entry);
    }
  },
  {
    urls: ["http://*/*", "https://*/*"],
    types: ["main_frame", "sub_frame", "media", "xmlhttprequest", "other"]
  },
  ["requestHeaders"]
);

function evictInFlight(details) {
  if (details && details.requestId) {
    inFlightHeaders.delete(details.requestId);
  }
}

if (browser.webRequest.onCompleted && typeof browser.webRequest.onCompleted.addListener === "function") {
  browser.webRequest.onCompleted.addListener(evictInFlight, { urls: ["http://*/*", "https://*/*"] });
}
if (browser.webRequest.onErrorOccurred && typeof browser.webRequest.onErrorOccurred.addListener === "function") {
  browser.webRequest.onErrorOccurred.addListener(evictInFlight, { urls: ["http://*/*", "https://*/*"] });
}

function buildResponseMeta(details) {
  const reqEntry = details.requestId ? inFlightHeaders.get(details.requestId) : null;
  const contentType = getHeaderValue(details.responseHeaders, "content-type");
  const contentLengthRaw = getHeaderValue(details.responseHeaders, "content-length");
  const rawContentLength = parseInt(contentLengthRaw, 10) || 0;
  const contentRangeRaw = getHeaderValue(details.responseHeaders, "content-range");
  const rangeInfo = parseContentRange(contentRangeRaw);
  const acceptRanges = getHeaderValue(details.responseHeaders, "accept-ranges").toLowerCase();
  const supportsRanges = rangeInfo.supportsRanges || acceptRanges.includes("bytes");
  const hasContentRange = contentRangeRaw.trim().length > 0;
  const totalSize = rangeInfo.totalSize > 0 ? rangeInfo.totalSize : rawContentLength;
  const contentDisposition = getHeaderValue(details.responseHeaders, "content-disposition");
  const suggestedFilename = parseContentDisposition(contentDisposition);
  const hasAttachmentDisposition = contentDisposition.toLowerCase().includes("attachment");
  const etag = getHeaderValue(details.responseHeaders, "etag").trim();
  const lastModified = getHeaderValue(details.responseHeaders, "last-modified").trim();

  return {
    contentType,
    rawContentLength,
    totalSize,
    supportsRanges,
    hasContentRange,
    suggestedFilename,
    hasAttachmentDisposition,
    etag,
    lastModified,
    requestHeaders: reqEntry ? reqEntry.headers : {},
    topLevelUrl: (reqEntry && reqEntry.topLevelUrl) || resolveTopLevelUrl(details),
    cookieStoreId: (reqEntry && reqEntry.cookieStoreId) || details.cookieStoreId || ""
  };
}

// Stage B & C — Blocking response observer for media/XHR/other so GeckoView allows
// `webRequest.filterResponseData` to attach cleanly without stalling streams.
// ALWAYS returns `{}` synchronously (never alters or blocks responses).
browser.webRequest.onHeadersReceived.addListener(
  (details) => {
    if (!port) return {};
    if (!details || !details.url || !details.url.startsWith("http")) return {};
    if (details.statusCode < 200 || details.statusCode >= 300) return {};

    const meta = buildResponseMeta(details);
    const lowerUrl = details.url.toLowerCase();
    const lowerCt = (meta.contentType || "").toLowerCase();
    const canFilter = !details.fromCache && typeof browser.webRequest.filterResponseData === "function";

    // Phase 7: Compact /youtubei/v1/player & mobile /watch?pbj=1 tee for YouTube SPA navigation
    if (
      (details.method === "POST" || details.method === "GET") &&
      isYoutubePlayerApiUrl(lowerUrl) &&
      lowerCt.includes("json")
    ) {
      if (canFilter) {
        attachYoutubePlayerApiFilter(details, meta.topLevelUrl);
      }
      return {};
    }

    // Vimeo player config & Skyfire playlist.json / master.json capture (check BEFORE content-type
    // because adaptive CDNs sometimes return text/plain or application/octet-stream for playlist.json)
    if (isVimeoConfigUrl(lowerUrl)) {
      if (canFilter) {
        attachVimeoJsonFilter(details, meta, true);
      }
      return {};
    }
    if (isVimeoPlaylistJsonUrl(lowerUrl)) {
      if (canFilter) {
        const attached = attachVimeoJsonFilter(details, meta, false);
        if (!attached) {
          emitDetectedMedia(details, { kind: "DASH", isManifest: true }, meta, "");
        }
      } else {
        emitDetectedMedia(details, { kind: "DASH", isManifest: true }, meta, "");
      }
      return {};
    }

    // Generic multi-quality JSON player configs & media source endpoints (allow fetch `other` and `text/plain`)
    if (
      (lowerCt.includes("json") || lowerCt.includes("text/plain")) &&
      (details.type === "xmlhttprequest" || details.type === "other") &&
      canFilter &&
      isGenericMediaConfigJsonUrl(lowerUrl)
    ) {
      attachGenericMediaJsonFilter(details, meta);
      return {};
    }

    const tabKey = String(details.tabId);
    const tabHasAdaptive = adaptiveManifestTabs.has(tabKey);
    const match = classifyMediaStream(
      details.url,
      meta.contentType,
      meta.totalSize,
      details.type,
      meta.hasAttachmentDisposition,
      meta.hasContentRange,
      tabHasAdaptive
    );
    if (match) {
      if (match.isManifest) {
        adaptiveManifestTabs.add(tabKey);
        const attached = canFilter && attachPassiveManifestFilter(details, match, meta);
        if (!attached) {
          emitDetectedMedia(details, match, meta, "");
        }
      } else {
        emitDetectedMedia(details, match, meta, "");
      }
      return {};
    }

    // Disguised HLS/DASH/MP4/WebM/FLV magic-byte sniffing with tight selective XHR guard
    if (
      canFilter &&
      !(tabHasAdaptive && details.type === "xmlhttprequest" && !meta.hasAttachmentDisposition) &&
      shouldMagicSniffAmbiguous(details, meta.contentType, meta.rawContentLength)
    ) {
      attachAmbiguousMagicFilter(details, meta);
    }

    return {};
  },
  {
    urls: ["http://*/*", "https://*/*"],
    types: ["media", "xmlhttprequest", "other"]
  },
  ["blocking", "responseHeaders"]
);

// Non-blocking observer for direct top-level / iframe media URLs (never attaches StreamFilter)
browser.webRequest.onHeadersReceived.addListener(
  (details) => {
    if (!port) return;
    if (!details || !details.url || !details.url.startsWith("http")) return;
    if (details.statusCode < 200 || details.statusCode >= 300) return;

    const meta = buildResponseMeta(details);
    const match = classifyMediaStream(
      details.url,
      meta.contentType,
      meta.totalSize,
      details.type,
      meta.hasAttachmentDisposition
    );
    if (match) {
      emitDetectedMedia(details, match, meta, "");
    }
  },
  {
    urls: ["http://*/*", "https://*/*"],
    types: ["main_frame", "sub_frame"]
  },
  ["responseHeaders"]
);

// ── Phase 7: YouTube Catalog & Passive SABR Context Capture ─────────────────

function uint8ToBase64(bytes) {
  if (!bytes || bytes.length === 0) return "";
  let bin = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
  }
  try {
    return btoa(bin);
  } catch (_) {
    return "";
  }
}

function readPbVarint(buf, state) {
  let result = 0;
  let shift = 0;
  while (state.pos < buf.length && shift < 53) {
    const b = buf[state.pos++];
    result += (b & 0x7f) * Math.pow(2, shift);
    if ((b & 0x80) === 0) return result;
    shift += 7;
  }
  while (state.pos < buf.length && (buf[state.pos++] & 0x80) !== 0) {}
  return result;
}

function skipPbField(buf, state, wireType) {
  if (wireType === 0) {
    readPbVarint(buf, state);
  } else if (wireType === 1) {
    state.pos += 8;
  } else if (wireType === 2) {
    const len = readPbVarint(buf, state);
    state.pos += len;
  } else if (wireType === 5) {
    state.pos += 4;
  } else {
    state.pos = buf.length;
  }
}

/**
 * Parses YouTube's VideoPlaybackAbrRequest protobuf body to extract ONLY:
 * - field 5: videoPlaybackUstreamerConfig (bytes)
 * - field 19 (StreamerContext):
 *   - 19.1: clientInfo (bytes)
 *   - 19.2: poToken (bytes)
 *   - 19.5 (repeated): sabrContexts { type: varint, value: bytes }
 * Explicitly DISCARDS field 19.3 (playback_cookie) so Vortex never steals live tab playback state.
 */
function parseSabrAbrRequestBody(rawBytes) {
  if (!rawBytes || rawBytes.length < 4) return null;
  let ustreamerConfigB64 = "";
  let clientInfoB64 = "";
  let poTokenB64 = "";
  const sabrContexts = [];

  const st = { pos: 0 };
  while (st.pos < rawBytes.length) {
    const tag = readPbVarint(rawBytes, st);
    const fn = Math.floor(tag / 8);
    const wt = tag & 7;
    if (fn <= 0) break;
    if (fn === 5 && wt === 2) {
      const len = readPbVarint(rawBytes, st);
      if (len > 0 && st.pos + len <= rawBytes.length) {
        ustreamerConfigB64 = uint8ToBase64(rawBytes.subarray(st.pos, st.pos + len));
      }
      st.pos += len;
    } else if (fn === 19 && wt === 2) {
      const len = readPbVarint(rawBytes, st);
      if (len > 0 && st.pos + len <= rawBytes.length) {
        const sub = rawBytes.subarray(st.pos, st.pos + len);
        const subSt = { pos: 0 };
        while (subSt.pos < sub.length) {
          const sTag = readPbVarint(sub, subSt);
          const sFn = Math.floor(sTag / 8);
          const sWt = sTag & 7;
          if (sFn <= 0) break;
          if (sFn === 1 && sWt === 2) {
            const sLen = readPbVarint(sub, subSt);
            if (sLen > 0 && subSt.pos + sLen <= sub.length) {
              clientInfoB64 = uint8ToBase64(sub.subarray(subSt.pos, subSt.pos + sLen));
            }
            subSt.pos += sLen;
          } else if (sFn === 2 && sWt === 2) {
            const sLen = readPbVarint(sub, subSt);
            if (sLen > 0 && subSt.pos + sLen <= sub.length) {
              poTokenB64 = uint8ToBase64(sub.subarray(subSt.pos, subSt.pos + sLen));
            }
            subSt.pos += sLen;
          } else if (sFn === 3) {
            // Explicitly DISCARD 19.3 playback_cookie!
            skipPbField(sub, subSt, sWt);
          } else if (sFn === 5 && sWt === 2) {
            const sLen = readPbVarint(sub, subSt);
            if (sLen > 0 && subSt.pos + sLen <= sub.length) {
              const ctxBuf = sub.subarray(subSt.pos, subSt.pos + sLen);
              const cSt = { pos: 0 };
              let cType = 0;
              let cValB64 = "";
              while (cSt.pos < ctxBuf.length) {
                const cTag = readPbVarint(ctxBuf, cSt);
                const cFn = Math.floor(cTag / 8);
                const cWt = cTag & 7;
                if (cFn === 1 && cWt === 0) {
                  cType = readPbVarint(ctxBuf, cSt);
                } else if (cFn === 2 && cWt === 2) {
                  const cLen = readPbVarint(ctxBuf, cSt);
                  if (cLen > 0 && cSt.pos + cLen <= ctxBuf.length) {
                    cValB64 = uint8ToBase64(ctxBuf.subarray(cSt.pos, cSt.pos + cLen));
                  }
                  cSt.pos += cLen;
                } else {
                  skipPbField(ctxBuf, cSt, cWt);
                }
              }
              if (cType > 0 && cValB64) {
                sabrContexts.push({ type: cType, valueB64: cValB64 });
              }
            }
            subSt.pos += sLen;
          } else {
            skipPbField(sub, subSt, sWt);
          }
        }
      }
      st.pos += len;
    } else {
      skipPbField(rawBytes, st, wt);
    }
  }
  if (!ustreamerConfigB64 && !clientInfoB64 && !poTokenB64) return null;
  return { ustreamerConfigB64, clientInfoB64, poTokenB64, sabrContexts };
}

function stripRnQueryParam(url) {
  return (url || "")
    .replace(/([?&])rn=[^&]*&/g, "$1")
    .replace(/[?&]rn=[^&]*$/, "");
}

function extractQueryParam(url, name) {
  try {
    return new URL(url).searchParams.get(name) || "";
  } catch (_) {
    return "";
  }
}

function extractYoutubeVideoIdFromUrl(url) {
  if (!url) return "";
  try {
    const u = new URL(url);
    const v = u.searchParams.get("v");
    if (v && v.length === 11) return v;
    const m = /\/(?:shorts|embed|live)\/([A-Za-z0-9_-]{11})/.exec(u.pathname);
    if (m) return m[1];
  } catch (_) {}
  return "";
}

function unwrapYoutubePlayerResponse(raw) {
  if (!raw || typeof raw !== "object") return null;
  if (raw.videoDetails && raw.videoDetails.videoId) return raw;
  if (raw.playerResponse && raw.playerResponse.videoDetails) return raw.playerResponse;
  if (Array.isArray(raw)) {
    for (let i = 0; i < raw.length; i++) {
      const item = raw[i];
      if (!item || typeof item !== "object") continue;
      if (item.playerResponse && item.playerResponse.videoDetails) return item.playerResponse;
      if (item.videoDetails && item.videoDetails.videoId) return item;
    }
  }
  return null;
}

function compactYoutubePlayerJson(rawInput) {
  const raw = unwrapYoutubePlayerResponse(rawInput);
  if (!raw || typeof raw !== "object") return null;
  const vd = raw.videoDetails;
  const videoId = vd && typeof vd.videoId === "string" ? vd.videoId : "";
  if (!videoId) return null;
  const sd = raw.streamingData || {};
  const mapFmt = (f) => {
    if (!f || !f.itag) return null;
    const out = {
      itag: Number(f.itag),
      mimeType: String(f.mimeType || ""),
      bitrate: Number(f.bitrate || f.averageBitrate || 0),
      width: Number(f.width || 0),
      height: Number(f.height || 0),
      fps: Number(f.fps || 0),
      qualityLabel: String(f.qualityLabel || ""),
      contentLength: String(f.contentLength || ""),
      lastModified: String(f.lastModified || ""),
      xtags: String(f.xtags || ""),
      audioChannels: Number(f.audioChannels || 0),
      url: typeof f.url === "string" && f.url.startsWith("http") ? f.url : ""
    };
    if (f.colorInfo) {
      out.colorInfo = {
        primaries: String(f.colorInfo.primaries || ""),
        transferCharacteristics: String(f.colorInfo.transferCharacteristics || "")
      };
    }
    if (f.audioTrack) {
      out.audioTrack = {
        id: String(f.audioTrack.id || ""),
        displayName: String(f.audioTrack.displayName || ""),
        audioIsDefault: !!f.audioTrack.audioIsDefault
      };
    }
    if (Array.isArray(f.drmFamilies) && f.drmFamilies.length > 0) {
      out.drmFamilies = f.drmFamilies.slice(0, 6).map(String);
    }
    return out;
  };
  const pc = raw.playerConfig && raw.playerConfig.mediaCommonConfig &&
    raw.playerConfig.mediaCommonConfig.mediaUstreamerRequestConfig;
  return {
    videoDetails: {
      videoId,
      title: String(vd.title || ""),
      author: String(vd.author || ""),
      lengthSeconds: String(vd.lengthSeconds || "0"),
      isLiveContent: !!vd.isLiveContent || !!vd.isLive
    },
    streamingData: {
      serverAbrStreamingUrl: String(sd.serverAbrStreamingUrl || ""),
      hlsManifestUrl: String(sd.hlsManifestUrl || ""),
      dashManifestUrl: String(sd.dashManifestUrl || ""),
      formats: Array.isArray(sd.formats) ? sd.formats.map(mapFmt).filter(Boolean).slice(0, 12) : [],
      adaptiveFormats: Array.isArray(sd.adaptiveFormats) ? sd.adaptiveFormats.map(mapFmt).filter(Boolean).slice(0, 48) : []
    },
    playerConfig: {
      videoPlaybackUstreamerConfig: pc && typeof pc.videoPlaybackUstreamerConfig === "string"
        ? pc.videoPlaybackUstreamerConfig
        : ""
    },
    playabilityStatus: {
      status: String((raw.playabilityStatus && raw.playabilityStatus.status) || ""),
      reason: String((raw.playabilityStatus && raw.playabilityStatus.reason) || "")
    }
  };
}

function forwardYoutubeCatalog(tabId, topLevelUrl, catalog) {
  if (!port || !catalog || !catalog.videoDetails || !catalog.videoDetails.videoId) return;
  const videoId = catalog.videoDetails.videoId;
  const key = String(tabId);
  ytStateByTab.set(key, { videoId, topLevelUrl, catalog });
  const catalogJson = JSON.stringify(catalog);
  if (catalogJson.length > MAX_MANIFEST_IPC_BYTES) return;
  try {
    port.postMessage({
      type: "yt_catalog_detected",
      topLevelUrl: topLevelUrl || "",
      videoId,
      catalogJson
    });
  } catch (_) {}
}

function attachYoutubePlayerApiFilter(details, topLevelUrl) {
  if (activeManifestFilterCount >= MAX_MANIFEST_FILTERS) return;
  if (typeof browser.webRequest.filterResponseData !== "function") return;
  let filter;
  try {
    filter = browser.webRequest.filterResponseData(details.requestId);
  } catch (_) {
    return;
  }
  activeManifestFilterCount++;
  let finished = false;
  let chunks = [];
  let total = 0;
  let overflowed = false;
  let safetyTimer = null;
  const release = () => {
    if (!finished) {
      finished = true;
      if (safetyTimer) { clearTimeout(safetyTimer); safetyTimer = null; }
      activeManifestFilterCount = Math.max(0, activeManifestFilterCount - 1);
      chunks = [];
    }
  };
  safetyTimer = setTimeout(release, FILTER_SAFETY_TIMEOUT_MS);
  filter.ondata = (ev) => {
    try {
      filter.write(ev.data);
      if (!overflowed) {
        const copy = new Uint8Array(ev.data.slice(0));
        if (total + copy.length > MAX_YT_PLAYER_TEE_BYTES) {
          overflowed = true;
          release();
          filter.disconnect();
        } else {
          chunks.push(copy);
          total += copy.length;
        }
      }
    } catch (_) {
      release();
      try { filter.disconnect(); } catch (__) {}
    }
  };
  filter.onstop = () => {
    try {
      filter.close();
      if (!overflowed && total > 0) {
        const text = new TextDecoder("utf-8", { fatal: false }).decode(concatUint8Arrays(chunks, total));
        const parsed = JSON.parse(text);
        const compact = compactYoutubePlayerJson(parsed);
        if (compact) {
          forwardYoutubeCatalog(details.tabId, topLevelUrl, compact);
        }
      }
    } catch (_) {} finally {
      release();
    }
  };
  filter.onerror = () => {
    release();
    try { filter.disconnect(); } catch (_) {}
  };
}

if (browser.runtime && browser.runtime.onMessage && typeof browser.runtime.onMessage.addListener === "function") {
  browser.runtime.onMessage.addListener((msg, sender) => {
    if (!msg || msg.type !== "yt_player_catalog" || !msg.catalog) return;
    const tabId = sender && sender.tab ? sender.tab.id : -1;
    const pageUrl = (sender && sender.tab && sender.tab.url) || msg.pageUrl || "";
    forwardYoutubeCatalog(tabId, pageUrl, msg.catalog);
  });
}

if (browser.webRequest.onBeforeRequest && typeof browser.webRequest.onBeforeRequest.addListener === "function") {
  browser.webRequest.onBeforeRequest.addListener(
    (details) => {
      if (!port || !details || details.method !== "POST") return;
      const url = details.url || "";
      if (!url.includes(".googlevideo.com/videoplayback")) return;
      // Reject pre-roll ad SABR streams strictly
      const lowerUrl = url.toLowerCase();
      if (lowerUrl.includes("adformat=") || lowerUrl.includes("oad=")) return;

      const topLevelUrl = resolveTopLevelUrl(details);
      const tabRec = ytStateByTab.get(String(details.tabId));
      const tabVideoId = (tabRec && tabRec.videoId) || extractYoutubeVideoIdFromUrl(topLevelUrl);
      const docid = extractQueryParam(url, "docid");
      if (docid && tabVideoId && docid !== tabVideoId) return;

      const rawList = details.requestBody && details.requestBody.raw;
      if (!Array.isArray(rawList) || rawList.length === 0) return;
      const parts = [];
      let totalLen = 0;
      for (const item of rawList) {
        if (item && item.bytes) {
          const u8 = new Uint8Array(item.bytes);
          parts.push(u8);
          totalLen += u8.length;
        }
      }
      if (totalLen === 0 || totalLen > 256 * 1024) return;
      const merged = parts.length === 1 ? parts[0] : concatUint8Arrays(parts, totalLen);
      const parsed = parseSabrAbrRequestBody(merged);
      if (!parsed) return;

      const videoId = docid || tabVideoId;
      if (!videoId) return;

      try {
        port.postMessage({
          type: "yt_sabr_context",
          topLevelUrl: topLevelUrl || "",
          videoId,
          streamingUrl: stripRnQueryParam(url),
          ustreamerConfigB64: parsed.ustreamerConfigB64,
          clientInfoB64: parsed.clientInfoB64,
          poTokenB64: parsed.poTokenB64,
          sabrContexts: parsed.sabrContexts
        });
      } catch (_) {}
    },
    {
      urls: ["https://*.googlevideo.com/videoplayback*"],
      types: ["xmlhttprequest", "media", "other"]
    },
    ["requestBody"]
  );
}

if (browser.webRequest.onBeforeRequest && typeof browser.webRequest.onBeforeRequest.addListener === "function") {
  // Clear per-tab dedup cache whenever a tab navigates or reloads so revisiting/reloading a page
  // always re-emits its media manifests cleanly.
  browser.webRequest.onBeforeRequest.addListener(
    (details) => {
      if (!details) return;
      const k = String(details.tabId);
      seenMediaByTab.delete(k);
      seenMediaByTab.delete("-1");
      adaptiveManifestTabs.delete(k);
      adaptiveManifestTabs.delete("-1");
      const nextYtId = extractYoutubeVideoIdFromUrl(details.url || "");
      const existingYt = ytStateByTab.get(k);
      if (existingYt && (!nextYtId || existingYt.videoId !== nextYtId)) {
        ytStateByTab.delete(k);
      }
    },
    {
      urls: ["http://*/*", "https://*/*"],
      types: ["main_frame"]
    }
  );
}

if (browser.tabs && browser.tabs.onUpdated && typeof browser.tabs.onUpdated.addListener === "function") {
  browser.tabs.onUpdated.addListener((tabId, changeInfo) => {
    if (changeInfo && changeInfo.status === "loading") {
      seenMediaByTab.delete(String(tabId));
      seenMediaByTab.delete("-1");
      adaptiveManifestTabs.delete(String(tabId));
      adaptiveManifestTabs.delete("-1");
    }
  });
}

if (browser.tabs && browser.tabs.onRemoved && typeof browser.tabs.onRemoved.addListener === "function") {
  browser.tabs.onRemoved.addListener((tabId) => {
    const k = String(tabId);
    seenMediaByTab.delete(k);
    adaptiveManifestTabs.delete(k);
    ytStateByTab.delete(k);
  });
}

connectNativePort();
