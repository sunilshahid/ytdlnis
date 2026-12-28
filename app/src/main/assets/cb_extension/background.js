"use strict";

const NATIVE_APP = "ytdlnis_cb";
const MIN_DIRECT_VIDEO_BYTES = 512 * 1024; // 512 KiB
const MAX_TRACKED_MEDIA_PER_TAB = 20;

const AD_OR_TRACKER_HINTS = [
  "doubleclick.net",
  "googlesyndication.com",
  "googleadservices.com",
  "google-analytics.com",
  "googletagmanager.com",
  "adservice.",
  "facebook.net",
  "scorecardresearch.com"
];

let port = null;
const seenMediaByTab = new Map();

function connectNativePort() {
  try {
    port = browser.runtime.connectNative(NATIVE_APP);
    port.onMessage.addListener(handleNativeMessage);
    port.onDisconnect.addListener(() => {
      port = null;
    });
    port.postMessage({ type: "bridge_ready" });
  } catch (e) {
    port = null;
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

async function getCookieHeaderForUrl(targetUrl) {
  if (!targetUrl) return { cookieHeader: "", netscapeCookies: "" };
  const storeIds = await getPrivateStoreIds();
  const pairs = [];
  const netscapeLines = ["# Netscape HTTP Cookie File"];
  const seenHeader = new Set();
  const seenNetscape = new Set();
  for (const storeId of storeIds) {
    try {
      const list = await browser.cookies.getAll({ url: targetUrl, storeId, partitionKey: {} });
      for (const c of list) {
        const cleanName = sanitizeNetscapeField(c.name);
        if (!cleanName) continue;
        const cleanVal = sanitizeNetscapeField(c.value);
        const hKey = cleanName + "=" + cleanVal;
        if (!seenHeader.has(hKey)) {
          seenHeader.add(hKey);
          pairs.push(hKey);
        }
        const dom = sanitizeNetscapeField(c.domain);
        const includeSub = dom.startsWith(".") ? "TRUE" : "FALSE";
        const path = sanitizeNetscapeField(c.path && c.path.startsWith("/") ? c.path : "/");
        const secure = c.secure ? "TRUE" : "FALSE";
        const exp = typeof c.expirationDate === "number" && c.expirationDate > 0
          ? String(Math.floor(c.expirationDate))
          : "0";
        const nLine = [dom, includeSub, path, secure, exp, cleanName, cleanVal].join("\t");
        if (dom && !seenNetscape.has(nLine)) {
          seenNetscape.add(nLine);
          netscapeLines.push(nLine);
        }
      }
    } catch (_) {}
  }
  return {
    cookieHeader: pairs.join("; "),
    netscapeCookies: netscapeLines.length > 1 ? netscapeLines.join("\n") + "\n" : ""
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
        const res = await getCookieHeaderForUrl(msg.url || "");
        port.postMessage({
          type: "response",
          reqId,
          ok: true,
          cookieHeader: res.cookieHeader,
          netscapeCookies: res.netscapeCookies
        });
        break;
      }
      case "reset_media_cache": {
        seenMediaByTab.clear();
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

function classifyMediaStream(url, contentType, contentLength) {
  const lowerUrl = (url || "").toLowerCase();
  const pathOnly = lowerUrl.split("?")[0].split("#")[0];
  const lowerCt = (contentType || "").toLowerCase().split(";")[0].trim();

  // Reject tiny HLS/DASH media chunks and obvious ad/tracker hosts
  if (pathOnly.endsWith(".ts") || pathOnly.endsWith(".m4s") || pathOnly.endsWith(".cmfv") || pathOnly.endsWith(".cmfa")) {
    return null;
  }
  for (const hint of AD_OR_TRACKER_HINTS) {
    if (lowerUrl.includes(hint)) return null;
  }

  // HLS manifests
  if (
    lowerCt === "application/vnd.apple.mpegurl" ||
    lowerCt === "application/x-mpegurl" ||
    lowerCt === "audio/mpegurl" ||
    pathOnly.endsWith(".m3u8")
  ) {
    return { kind: "HLS", isManifest: true };
  }

  // DASH manifests
  if (lowerCt === "application/dash+xml" || pathOnly.endsWith(".mpd")) {
    return { kind: "DASH", isManifest: true };
  }

  // Direct progressive video >= 512 KiB
  if (
    lowerCt === "video/mp4" ||
    lowerCt === "video/webm" ||
    lowerCt === "video/x-matroska" ||
    lowerCt === "video/quicktime"
  ) {
    if (contentLength >= MIN_DIRECT_VIDEO_BYTES || contentLength === 0) {
      return { kind: lowerCt.replace("video/", "").toUpperCase(), isManifest: false };
    }
  }

  return null;
}

// Strictly READ-ONLY passive observer — never blocks, proxies, or modifies requests.
browser.webRequest.onHeadersReceived.addListener(
  (details) => {
    if (!port) return;
    if (!details || !details.url || !details.url.startsWith("http")) return;
    if (details.statusCode < 200 || details.statusCode >= 300) return;

    const contentType = getHeaderValue(details.responseHeaders, "content-type");
    const contentLengthRaw = getHeaderValue(details.responseHeaders, "content-length");
    const contentLength = parseInt(contentLengthRaw, 10) || 0;

    const match = classifyMediaStream(details.url, contentType, contentLength);
    if (!match) return;

    const tabKey = String(details.tabId);
    let tabSet = seenMediaByTab.get(tabKey);
    if (!tabSet) {
      tabSet = new Set();
      seenMediaByTab.set(tabKey, tabSet);
    }
    if (tabSet.has(details.url)) return;
    if (tabSet.size >= MAX_TRACKED_MEDIA_PER_TAB) {
      const oldest = tabSet.values().next().value;
      if (oldest) tabSet.delete(oldest);
    }
    tabSet.add(details.url);

    try {
      port.postMessage({
        type: "media_detected",
        url: details.url,
        kind: match.kind,
        isManifest: match.isManifest,
        contentType,
        contentLength,
        documentUrl: details.documentUrl || details.originUrl || ""
      });
    } catch (_) {}
  },
  {
    urls: ["http://*/*", "https://*/*"],
    types: ["main_frame", "sub_frame", "media", "xmlhttprequest", "other"]
  },
  ["responseHeaders"]
);

connectNativePort();
