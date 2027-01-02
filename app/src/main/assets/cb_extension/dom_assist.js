"use strict";

(function () {
  function safeText(v) {
    return typeof v === "string" ? v.trim() : "";
  }

  function isHttpUrl(u) {
    return typeof u === "string" && (u.startsWith("http://") || u.startsWith("https://"));
  }

  function resolveUrl(raw) {
    const s = safeText(raw);
    if (!s || s.startsWith("blob:") || s.startsWith("data:") || s.startsWith("javascript:")) {
      return "";
    }
    try {
      const resolved = new URL(s, document.baseURI || location.href).href;
      return isHttpUrl(resolved) ? resolved : "";
    } catch (_) {
      return "";
    }
  }

  function isNoiseMediaUrl(url) {
    const l = (url || "").toLowerCase();
    const path = l.split("?")[0].split("#")[0];
    const noiseHints = [
      "mediabook", "/preview", "_preview", "-preview", "preview.",
      "/previews/", "/thumb/", "/thumbs/", "/thumbnail", "flipbook",
      "/teaser", "/sprite", "/preroll", "/midroll", "/ads/", "/advert",
      "/chop/", "/parcel/", "doubleclick.net", "googlesyndication.com"
    ];
    for (let i = 0; i < noiseHints.length; i++) {
      if (l.includes(noiseHints[i])) return true;
    }
    if (/(?:^|[/_-])(?:seg|segment|chunk|frag|fragment|init)[-_.]?\d*(?:[-_.][a-z0-9]+)*\.(?:mp4|m4v|m4a|webm|ts|m4s)$/i.test(path)) {
      return true;
    }
    return false;
  }

  function inferHeight(raw) {
    const m = /(?:^|[^0-9])(4320|2880|2160|1440|1080|720|540|480|360|240)p?(?:$|[^0-9])/i.exec(String(raw || ""));
    return m ? parseInt(m[1], 10) || 0 : 0;
  }

  function isAcceptedMediaUrl(resolved) {
    if (!resolved || isNoiseMediaUrl(resolved)) return false;
    const lower = resolved.toLowerCase();
    const path = lower.split("?")[0].split("#")[0];
    return (
      path.endsWith(".m3u8") ||
      lower.includes(".m3u8?") ||
      path.endsWith(".mpd") ||
      lower.includes(".mpd?") ||
      path.endsWith("/playlist.json") ||
      path.endsWith("/master.json") ||
      /\.(mp4|m4v|webm|mkv|mov)$/i.test(path)
    );
  }

  const ogTitleEl = document.querySelector('meta[property="og:title"], meta[name="twitter:title"]');
  const ogImageEl = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
  const pageTitle = safeText(document.title);
  const ogTitle = safeText(ogTitleEl && ogTitleEl.getAttribute("content"));
  let posterUrl = resolveUrl(ogImageEl && ogImageEl.getAttribute("content"));

  const videoElements = [];
  const seenSrcs = new Set();

  function addDiscoveredMedia(rawUrl, heightHint, isAudio, durationSec, widthHint, elPoster) {
    if (videoElements.length >= 28) return;
    const resolved = resolveUrl(rawUrl);
    if (!resolved || seenSrcs.has(resolved) || !isAcceptedMediaUrl(resolved)) return;
    seenSrcs.add(resolved);
    let h = 0;
    if (typeof heightHint === "number" && Number.isFinite(heightHint) && heightHint >= 144 && heightHint <= 4320) {
      h = Math.round(heightHint);
    } else if (Array.isArray(heightHint) && heightHint.length > 0) {
      h = inferHeight(heightHint[0]);
    } else if (heightHint) {
      h = inferHeight(heightHint);
    }
    if (!h) h = inferHeight(resolved);
    videoElements.push({
      src: resolved,
      isAudio: !!isAudio,
      width: Number(widthHint) || 0,
      height: h,
      duration: Number.isFinite(durationSec) && durationSec > 0 ? durationSec : 0,
      currentTime: 0,
      poster: elPoster || posterUrl
    });
  }
  const nodes = document.querySelectorAll("video, audio");
  for (let i = 0; i < nodes.length && videoElements.length < 12; i++) {
    const el = nodes[i];
    const tag = (el.tagName || "").toLowerCase();
    const isAudio = tag === "audio";
    const width = Number(el.videoWidth) || 0;
    const height = Number(el.videoHeight) || 0;
    const duration = Number.isFinite(el.duration) && el.duration > 0 ? el.duration : 0;
    const currentTime = Number.isFinite(el.currentTime) && el.currentTime >= 0 ? el.currentTime : 0;
    const elPoster = !isAudio ? resolveUrl(el.poster || el.getAttribute("poster")) : "";
    if (!posterUrl && elPoster) posterUrl = elPoster;

    const candidates = [];
    const directSrc = resolveUrl(el.currentSrc || el.src || el.getAttribute("src"));
    if (directSrc && !isNoiseMediaUrl(directSrc)) candidates.push(directSrc);
    const sourceNodes = el.querySelectorAll("source");
    for (let j = 0; j < sourceNodes.length && candidates.length < 6; j++) {
      const sUrl = resolveUrl(sourceNodes[j].src || sourceNodes[j].getAttribute("src"));
      if (sUrl && !isNoiseMediaUrl(sUrl) && !candidates.includes(sUrl)) candidates.push(sUrl);
    }

    if (candidates.length === 0) {
      if (width > 0 || height > 0 || duration > 0 || elPoster) {
        videoElements.push({
          src: "",
          isAudio,
          width,
          height,
          duration,
          currentTime,
          poster: elPoster
        });
      }
    } else {
      for (const src of candidates) {
        if (seenSrcs.has(src)) continue;
        seenSrcs.add(src);
        videoElements.push({
          src,
          isAudio,
          width,
          height: height || inferHeight(src),
          duration,
          currentTime,
          poster: elPoster
        });
      }
    }
  }

  const primaryDuration = videoElements.length > 0 ? (videoElements[0].duration || 0) : 0;

  // Xray-safe runtime JS object walker: discovers decoded multi-quality source arrays and
  // embedded player configs (Vimeo playerConfig, mediaDefinitions, sources, streams, files)
  // using plain index loops only (no .map/.filter/.slice on page-realm objects).
  function walkRuntimeMediaObject(node, depth, visited) {
    if (!node || depth > 5 || videoElements.length >= 28) return;
    if (typeof node !== "object") return;
    if (visited.has(node)) return;
    visited.add(node);

    try {
      // Vimeo playerConfig.request.files / files shape
      const files = (node.request && node.request.files) || node.files;
      if (files && typeof files === "object") {
        const hls = files.hls;
        if (hls && hls.cdns && typeof hls.cdns === "object") {
          const cdnKeys = Object.keys(hls.cdns);
          const pref = hls.default_cdn && hls.cdns[hls.default_cdn] ? hls.default_cdn : cdnKeys[0];
          const cdn = pref ? hls.cdns[pref] : null;
          if (cdn) {
            const u = cdn.url || cdn.avc_url;
            if (typeof u === "string") addDiscoveredMedia(u, 0, false, primaryDuration, 0, posterUrl);
          }
        }
        const dash = files.dash;
        if (dash && dash.cdns && typeof dash.cdns === "object") {
          const cdnKeys = Object.keys(dash.cdns);
          const pref = dash.default_cdn && dash.cdns[dash.default_cdn] ? dash.default_cdn : cdnKeys[0];
          const cdn = pref ? dash.cdns[pref] : null;
          if (cdn) {
            const u = cdn.url || cdn.avc_url;
            if (typeof u === "string") addDiscoveredMedia(u, 0, false, primaryDuration, 0, posterUrl);
          }
        }
        const prog = files.progressive;
        if (prog && typeof prog.length === "number") {
          const pCap = Math.min(prog.length, 8);
          for (let i = 0; i < pCap; i++) {
            const p = prog[i];
            if (p && typeof p === "object" && typeof p.url === "string") {
              addDiscoveredMedia(p.url, p.height || p.quality || 0, false, primaryDuration, p.width || 0, posterUrl);
            }
          }
        }
      }
    } catch (_) {}

    try {
      const len = typeof node.length === "number" && node.length >= 0 && node.length <= 200 ? node.length : -1;
      if (len >= 0 && (Array.isArray(node) || typeof node[0] !== "undefined")) {
        for (let i = 0; i < len && videoElements.length < 28; i++) {
          let item;
          try { item = node[i]; } catch (_) { continue; }
          if (item && typeof item === "object") {
            walkRuntimeMediaObject(item, depth + 1, visited);
          }
        }
        return;
      }
    } catch (_) {}

    try {
      const urlKeys = [
        "videoUrl", "video_url", "hlsUrl", "hls_url", "dashUrl", "dash_url",
        "mp4Url", "mp4_url", "avc_url", "streamUrl", "stream_url",
        "manifestUrl", "manifest_url", "src", "file", "url"
      ];
      for (let i = 0; i < urlKeys.length; i++) {
        let v;
        try { v = node[urlKeys[i]]; } catch (_) { continue; }
        if (typeof v === "string" && (v.startsWith("http://") || v.startsWith("https://"))) {
          let qHint = 0;
          try {
            qHint = node.height || node.quality || node.label || node.res || node.resolution || 0;
          } catch (_) {}
          addDiscoveredMedia(v, qHint, false, primaryDuration, 0, posterUrl);
          break;
        }
      }
    } catch (_) {}

    const childKeys = [
      "mediaDefinitions", "sources", "streams", "qualities", "formats",
      "playlist", "request", "player", "config", "clip", "video", "data",
      "clip_page_config", "playerConfig", "props", "pageProps"
    ];
    for (let i = 0; i < childKeys.length && videoElements.length < 28; i++) {
      let child;
      try { child = node[childKeys[i]]; } catch (_) { continue; }
      if (child && typeof child === "object") {
        walkRuntimeMediaObject(child, depth + 1, visited);
      }
    }
  }

  try {
    const pageWin = (typeof window.wrappedJSObject !== "undefined" && window.wrappedJSObject)
      ? window.wrappedJSObject
      : window;
    const winKeys = Object.keys(pageWin);
    const keyCap = Math.min(winKeys.length, 450);
    const visited = new Set();
    const interestingKeyRe = /^(?:flashvars|playerConfig|player_config|videoConfig|video_config|mediaConfig|streamConfig|vimeo|clip_page_config|videoData|playerData|pageConfig|jwConfig|hlsConfig|__INITIAL_STATE__|__NEXT_DATA__|mediaDefinitions|videoSources|sources|video_info|videoInfo|media_info|stream_info|player_obj|video_obj|hls_)/i;
    for (let i = 0; i < keyCap && videoElements.length < 28; i++) {
      const k = winKeys[i];
      if (!interestingKeyRe.test(k)) continue;
      let val;
      try { val = pageWin[k]; } catch (_) { continue; }
      if (val && typeof val === "object") {
        walkRuntimeMediaObject(val, 0, visited);
      }
    }
  } catch (_) {}

  // Generic inline <script> source list scan for multi-quality HLS/DASH/MP4/Vimeo players
  // that embed sibling quality URLs in page config JSON
  try {
    const scripts = document.getElementsByTagName("script");
    const cap = Math.min(scripts.length, 40);
    for (let i = 0; i < cap && videoElements.length < 28; i++) {
      const txt = scripts[i].textContent || "";
      if (!txt || txt.length > 512 * 1024) continue;
      if (
        !txt.includes(".m3u8") &&
        !txt.includes(".mpd") &&
        !txt.includes("playlist.json") &&
        !txt.includes("master.json") &&
        !txt.includes("mediaDefinitions") &&
        !txt.includes("videoUrl") &&
        !txt.includes("playerConfig") &&
        !txt.includes("avc_url") &&
        !txt.includes("vimeocdn")
      ) {
        continue;
      }
      const unescaped = txt.replace(/\\\//g, "/");
      // 1. Match sibling quality+URL pairs inside JSON-like source definitions
      const objRe = /\{[^{}]{8,1000}?(?:"(?:videoUrl|video_url|hlsUrl|hls_url|dashUrl|dash_url|mp4Url|avc_url|streamUrl|manifestUrl|src|file|url)"\s*:\s*"(https?:\/\/[^"]+)")[^{}]{0,450}?\}/g;
      let m;
      while ((m = objRe.exec(unescaped)) !== null && videoElements.length < 28) {
        const snippet = m[0];
        const rawUrl = m[1];
        let h = 0;
        const qm = /"(?:quality|height|label|res|resolution)"\s*:\s*(?:\[?\s*)?"?([0-9]{3,4})p?"?/i.exec(snippet);
        if (qm) h = parseInt(qm[1], 10) || 0;
        addDiscoveredMedia(rawUrl, h, false, primaryDuration, 0, posterUrl);
      }

      // 2. Direct manifest URLs embedded inside inline player configs (HLS/DASH/Vimeo playlist.json)
      const manifestRe = /"(https?:\/\/[^"\\]{12,1500}?(?:\.m3u8|\.mpd|\/playlist\.json|\/master\.json)(?:\?[^"\\]*)?)"/gi;
      let mm;
      while ((mm = manifestRe.exec(unescaped)) !== null && videoElements.length < 28) {
        addDiscoveredMedia(mm[1], 0, false, primaryDuration, 0, posterUrl);
      }
    }
  } catch (_) {}

  return {
    pageUrl: location.href || "",
    pageTitle,
    ogTitle,
    posterUrl,
    videoElements
  };
})();
