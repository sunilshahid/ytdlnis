// YTDLnis Confidential Browser — Read-only YouTube Catalog Assist
// Host-scoped strictly to *://*.youtube.com/*, run_at: document_idle.
// Uses plain index loops (never pageArray.map(fn)) to remain 100% safe under
// Gecko's Cross-Compartment Wrapper (Xray) security membrane.

(function () {
  "use strict";

  let lastSentVideoId = "";
  let lastSeenHref = location.href || "";

  function currentUrlVideoId() {
    try {
      const u = new URL(location.href);
      const v = u.searchParams.get("v");
      if (v && v.length === 11) return v;
      const m = /\/(?:shorts|embed|live)\/([A-Za-z0-9_-]{11})/.exec(u.pathname);
      if (m) return m[1];
    } catch (_) {}
    return "";
  }

  function safeStr(v) {
    return typeof v === "string" ? v : "";
  }

  function safeNum(v) {
    const n = Number(v);
    return Number.isFinite(n) ? n : 0;
  }

  function safeReadList(arr, maxLen, mapper) {
    const out = [];
    if (!arr || typeof arr !== "object") return out;
    let len = 0;
    try {
      len = safeNum(arr.length);
    } catch (_) {
      return out;
    }
    const cap = Math.min(len, maxLen);
    for (let i = 0; i < cap; i++) {
      try {
        const item = arr[i];
        const mapped = mapper(item);
        if (mapped) out.push(mapped);
      } catch (_) {}
    }
    return out;
  }

  function projectFormat(f) {
    if (!f || typeof f !== "object") return null;
    const itag = safeNum(f.itag);
    if (!itag) return null;
    const rawUrl = safeStr(f.url);
    const out = {
      itag,
      mimeType: safeStr(f.mimeType),
      bitrate: safeNum(f.bitrate || f.averageBitrate),
      width: safeNum(f.width),
      height: safeNum(f.height),
      fps: safeNum(f.fps),
      qualityLabel: safeStr(f.qualityLabel),
      contentLength: f.contentLength != null ? String(f.contentLength) : "",
      lastModified: f.lastModified != null ? String(f.lastModified) : "",
      xtags: safeStr(f.xtags),
      audioChannels: safeNum(f.audioChannels),
      audioQuality: safeStr(f.audioQuality),
      approxDurationMs: f.approxDurationMs != null ? String(f.approxDurationMs) : "",
      url: rawUrl.startsWith("http") ? rawUrl : ""
    };
    try {
      const ci = f.colorInfo;
      if (ci && typeof ci === "object") {
        out.colorInfo = {
          primaries: safeStr(ci.primaries),
          transferCharacteristics: safeStr(ci.transferCharacteristics)
        };
      }
    } catch (_) {}
    try {
      const at = f.audioTrack;
      if (at && typeof at === "object") {
        out.audioTrack = {
          id: safeStr(at.id),
          displayName: safeStr(at.displayName),
          audioIsDefault: !!at.audioIsDefault
        };
      }
    } catch (_) {}
    try {
      const df = f.drmFamilies;
      if (df && typeof df === "object" && safeNum(df.length) > 0) {
        const fams = safeReadList(df, 6, (x) => (x != null ? String(x) : ""));
        if (fams.length > 0) out.drmFamilies = fams;
      }
    } catch (_) {}
    return out;
  }

  function extractCompactCatalog(raw) {
    if (!raw) return null;
    let obj = raw;
    if (typeof obj === "string") {
      try {
        obj = JSON.parse(obj);
      } catch (_) {
        return null;
      }
    }
    if (!obj || typeof obj !== "object") return null;

    let vd;
    try {
      vd = obj.videoDetails;
    } catch (_) {
      return null;
    }
    const videoId = vd ? safeStr(vd.videoId) : "";
    if (!videoId) return null;

    let sd = null;
    try {
      sd = obj.streamingData;
    } catch (_) {}
    const formats = sd ? safeReadList(sd.formats, 12, projectFormat) : [];
    const adaptiveFormats = sd ? safeReadList(sd.adaptiveFormats, 48, projectFormat) : [];

    let ps = null;
    try {
      ps = obj.playabilityStatus;
    } catch (_) {}

    let ustreamerCfg = "";
    try {
      const pc = obj.playerConfig &&
        obj.playerConfig.mediaCommonConfig &&
        obj.playerConfig.mediaCommonConfig.mediaUstreamerRequestConfig;
      if (pc) ustreamerCfg = safeStr(pc.videoPlaybackUstreamerConfig);
    } catch (_) {}

    let isUnlisted = false;
    try {
      const mf = obj.microformat && obj.microformat.playerMicroformatRenderer;
      isUnlisted = !!(mf && mf.isUnlisted);
    } catch (_) {}

    return {
      videoDetails: {
        videoId,
        title: safeStr(vd.title),
        author: safeStr(vd.author),
        lengthSeconds: vd.lengthSeconds != null ? String(vd.lengthSeconds) : "0",
        isLiveContent: !!vd.isLiveContent || !!vd.isLive
      },
      streamingData: {
        serverAbrStreamingUrl: sd ? safeStr(sd.serverAbrStreamingUrl) : "",
        hlsManifestUrl: sd ? safeStr(sd.hlsManifestUrl) : "",
        dashManifestUrl: sd ? safeStr(sd.dashManifestUrl) : "",
        expiresInSeconds: sd && sd.expiresInSeconds != null ? String(sd.expiresInSeconds) : "",
        formats,
        adaptiveFormats
      },
      playerConfig: {
        videoPlaybackUstreamerConfig: ustreamerCfg
      },
      playabilityStatus: {
        status: ps ? safeStr(ps.status) : "",
        reason: ps ? safeStr(ps.reason) : ""
      },
      microformat: {
        isUnlisted
      }
    };
  }

  function extractFromInlineScripts(expectedVideoId) {
    try {
      const scripts = document.getElementsByTagName("script");
      const cap = Math.min(scripts.length, 40);
      for (let i = 0; i < cap; i++) {
        const txt = scripts[i].textContent || "";
        if (!txt || txt.length > 2 * 1024 * 1024) continue;
        const markerIdx = txt.indexOf("ytInitialPlayerResponse");
        if (markerIdx < 0) continue;
        if (expectedVideoId && !txt.includes(expectedVideoId)) continue;
        const braceStart = txt.indexOf("{", markerIdx);
        if (braceStart < 0) continue;
        // Walk balanced braces respecting strings/escapes to slice exact JSON object
        let depth = 0;
        let inStr = false;
        let escaped = false;
        let endIdx = -1;
        for (let j = braceStart; j < txt.length; j++) {
          const ch = txt[j];
          if (inStr) {
            if (escaped) {
              escaped = false;
            } else if (ch === "\\") {
              escaped = true;
            } else if (ch === '"') {
              inStr = false;
            }
          } else {
            if (ch === '"') {
              inStr = true;
            } else if (ch === "{") {
              depth++;
            } else if (ch === "}") {
              depth--;
              if (depth === 0) {
                endIdx = j + 1;
                break;
              }
            }
          }
        }
        if (endIdx > braceStart) {
          try {
            const parsed = JSON.parse(txt.slice(braceStart, endIdx));
            if (parsed && parsed.videoDetails && parsed.videoDetails.videoId) {
              if (!expectedVideoId || parsed.videoDetails.videoId === expectedVideoId) {
                return parsed;
              }
            }
          } catch (_) {}
        }
      }
    } catch (_) {}
    return null;
  }

  function findRawPlayerResponse(pageWin) {
    const urlVid = currentUrlVideoId();
    const candidates = [];
    if (pageWin) {
      try {
        const moviePlayer = document.getElementById("movie_player");
        const unwrapped = moviePlayer && (moviePlayer.wrappedJSObject || moviePlayer);
        if (unwrapped && typeof unwrapped.getPlayerResponse === "function") {
          const pr = unwrapped.getPlayerResponse();
          if (pr) candidates.push(pr);
        }
      } catch (_) {}
      try {
        if (pageWin.ytInitialPlayerResponse) candidates.push(pageWin.ytInitialPlayerResponse);
      } catch (_) {}
      try {
        const cfg = pageWin.ytplayer && pageWin.ytplayer.config && pageWin.ytplayer.config.args;
        if (cfg && cfg.raw_player_response) candidates.push(cfg.raw_player_response);
        if (cfg && cfg.player_response) candidates.push(cfg.player_response);
      } catch (_) {}
      try {
        if (pageWin.ytplayer && pageWin.ytplayer.bootstrapPlayerResponse) {
          candidates.push(pageWin.ytplayer.bootstrapPlayerResponse);
        }
      } catch (_) {}
    }

    for (let i = 0; i < candidates.length; i++) {
      const catalog = extractCompactCatalog(candidates[i]);
      if (!catalog) continue;
      if (!urlVid || catalog.videoDetails.videoId === urlVid) {
        return catalog;
      }
    }

    // Fallback: parse embedded ytInitialPlayerResponse JSON directly from inline <script>
    const scriptRaw = extractFromInlineScripts(urlVid);
    if (scriptRaw) {
      const catalog = extractCompactCatalog(scriptRaw);
      if (catalog && (!urlVid || catalog.videoDetails.videoId === urlVid)) {
        return catalog;
      }
    }
    return null;
  }

  function tryReportCatalog(force) {
    try {
      const pageWin = window.wrappedJSObject || window;
      const catalog = findRawPlayerResponse(pageWin);
      if (!catalog || !catalog.videoDetails || !catalog.videoDetails.videoId) return false;
      const vid = catalog.videoDetails.videoId;
      if (!force && vid === lastSentVideoId) return true;
      lastSentVideoId = vid;
      browser.runtime.sendMessage({
        type: "yt_player_catalog",
        videoId: vid,
        pageUrl: location.href,
        catalog
      }).catch(() => {});
      return true;
    } catch (_) {
      return false;
    }
  }

  function scheduleCatalogChecks() {
    lastSentVideoId = "";
    setTimeout(() => tryReportCatalog(false), 250);
    setTimeout(() => tryReportCatalog(false), 900);
    setTimeout(() => tryReportCatalog(false), 2000);
  }

  tryReportCatalog(false);
  setTimeout(() => tryReportCatalog(false), 800);

  // Desktop YouTube SPA + Mobile m.youtube.com SPA events
  window.addEventListener("yt-navigate-finish", scheduleCatalogChecks);
  window.addEventListener("state-navigateend", scheduleCatalogChecks);
  window.addEventListener("popstate", scheduleCatalogChecks);

  // Lightweight URL watcher for m.youtube.com history.pushState transitions
  setInterval(() => {
    const href = location.href || "";
    if (href !== lastSeenHref) {
      lastSeenHref = href;
      scheduleCatalogChecks();
    }
  }, 1000);

  if (browser.runtime && browser.runtime.onMessage && typeof browser.runtime.onMessage.addListener === "function") {
    browser.runtime.onMessage.addListener((msg) => {
      if (msg && msg.cmd === "rescan_yt_catalog") {
        const found = tryReportCatalog(true);
        return Promise.resolve({ ok: true, found });
      }
      return undefined;
    });
  }
})();
