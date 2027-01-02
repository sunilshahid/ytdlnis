// YTDLnis Confidential Browser — Read-only YouTube Catalog Assist (Phase 7)
// Host-scoped strictly to *://*.youtube.com/*, run_at: document_idle.
// Extracts ONLY 5 allowlisted sub-objects BEFORE serialization for fast Xray-safe access
// without buffering 1-2 MB HTML pages through StreamFilter.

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

  function findRawPlayerResponse(pageWin) {
    if (!pageWin) return null;
    const urlVid = currentUrlVideoId();
    const candidates = [];
    try { if (pageWin.ytInitialPlayerResponse) candidates.push(pageWin.ytInitialPlayerResponse); } catch (_) {}
    try {
      const cfg = pageWin.ytplayer && pageWin.ytplayer.config && pageWin.ytplayer.config.args;
      if (cfg && cfg.raw_player_response) candidates.push(cfg.raw_player_response);
    } catch (_) {}
    try {
      if (pageWin.ytplayer && pageWin.ytplayer.bootstrapPlayerResponse) {
        candidates.push(pageWin.ytplayer.bootstrapPlayerResponse);
      }
    } catch (_) {}
    try {
      const moviePlayer = document.getElementById("movie_player");
      const unwrapped = moviePlayer && (moviePlayer.wrappedJSObject || moviePlayer);
      if (unwrapped && typeof unwrapped.getPlayerResponse === "function") {
        const pr = unwrapped.getPlayerResponse();
        if (pr) candidates.push(pr);
      }
    } catch (_) {}

    if (urlVid) {
      for (const c of candidates) {
        const cid = c && c.videoDetails && typeof c.videoDetails.videoId === "string" ? c.videoDetails.videoId : "";
        if (cid === urlVid) return c;
      }
      return null;
    }
    return candidates[0] || null;
  }

  function projectFormat(f) {
    if (!f || typeof f !== "object") return null;
    const itag = Number(f.itag || 0);
    if (!itag) return null;
    const out = {
      itag,
      mimeType: typeof f.mimeType === "string" ? f.mimeType : "",
      bitrate: Number(f.bitrate || f.averageBitrate || 0),
      width: Number(f.width || 0),
      height: Number(f.height || 0),
      fps: Number(f.fps || 0),
      qualityLabel: typeof f.qualityLabel === "string" ? f.qualityLabel : "",
      contentLength: String(f.contentLength || ""),
      lastModified: String(f.lastModified || ""),
      xtags: typeof f.xtags === "string" ? f.xtags : "",
      audioChannels: Number(f.audioChannels || 0),
      audioQuality: typeof f.audioQuality === "string" ? f.audioQuality : "",
      approxDurationMs: String(f.approxDurationMs || ""),
      url: typeof f.url === "string" && f.url.startsWith("http") ? f.url : ""
    };
    if (f.colorInfo && typeof f.colorInfo === "object") {
      out.colorInfo = {
        primaries: String(f.colorInfo.primaries || ""),
        transferCharacteristics: String(f.colorInfo.transferCharacteristics || "")
      };
    }
    if (f.audioTrack && typeof f.audioTrack === "object") {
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
  }

  function extractCompactCatalog(raw) {
    if (!raw || typeof raw !== "object") return null;
    const vd = raw.videoDetails;
    const videoId = vd && typeof vd.videoId === "string" ? vd.videoId : "";
    if (!videoId) return null;

    const sd = raw.streamingData || {};
    const formats = Array.isArray(sd.formats)
      ? sd.formats.map(projectFormat).filter(Boolean).slice(0, 12)
      : [];
    const adaptiveFormats = Array.isArray(sd.adaptiveFormats)
      ? sd.adaptiveFormats.map(projectFormat).filter(Boolean).slice(0, 48)
      : [];

    const ps = raw.playabilityStatus || {};
    const pc = raw.playerConfig && raw.playerConfig.mediaCommonConfig &&
      raw.playerConfig.mediaCommonConfig.mediaUstreamerRequestConfig;
    const ustreamerCfg = pc && typeof pc.videoPlaybackUstreamerConfig === "string"
      ? pc.videoPlaybackUstreamerConfig
      : "";
    const mf = raw.microformat && raw.microformat.playerMicroformatRenderer;

    return {
      videoDetails: {
        videoId,
        title: typeof vd.title === "string" ? vd.title : "",
        author: typeof vd.author === "string" ? vd.author : "",
        lengthSeconds: String(vd.lengthSeconds || "0"),
        isLiveContent: !!vd.isLiveContent || !!vd.isLive
      },
      streamingData: {
        serverAbrStreamingUrl:
          typeof sd.serverAbrStreamingUrl === "string" ? sd.serverAbrStreamingUrl : "",
        hlsManifestUrl:
          typeof sd.hlsManifestUrl === "string" ? sd.hlsManifestUrl : "",
        dashManifestUrl:
          typeof sd.dashManifestUrl === "string" ? sd.dashManifestUrl : "",
        expiresInSeconds: String(sd.expiresInSeconds || ""),
        formats,
        adaptiveFormats
      },
      playerConfig: {
        videoPlaybackUstreamerConfig: ustreamerCfg
      },
      playabilityStatus: {
        status: typeof ps.status === "string" ? ps.status : "",
        reason: typeof ps.reason === "string" ? ps.reason : ""
      },
      microformat: {
        isUnlisted: !!(mf && mf.isUnlisted)
      }
    };
  }

  function tryReportCatalog(force) {
    try {
      const pageWin = window.wrappedJSObject || window;
      const raw = findRawPlayerResponse(pageWin);
      if (!raw) return false;
      const catalog = extractCompactCatalog(raw);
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
