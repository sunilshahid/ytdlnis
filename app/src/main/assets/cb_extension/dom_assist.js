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

  const GENERIC_TITLES = new Set([
    "reddit - the heart of the internet",
    "reddit - dive into anything",
    "reddit",
    "soundcloud",
    "home / x",
    "x",
    "vimeo",
    "youtube",
    "youtube music",
    "dailymotion"
  ]);

  function cleanTitleText(raw) {
    let t = safeText(raw).replace(/\s+/g, " ");
    if (!t) return "";
    // Strip common site boilerplate suffixes
    t = t
      .replace(/\s*:\s*r\/[a-z0-9_]+$/i, "")
      .replace(/\s*[\-|•·]\s*(?:YouTube|YouTube Music|Vimeo|Dailymotion|Reddit|SoundCloud|X)$/i, "")
      .replace(/\s+on\s+SoundCloud$/i, "")
      .trim();
    if (!t || GENERIC_TITLES.has(t.toLowerCase())) return "";
    return t;
  }

  function extractSlugTitle(rawHref) {
    try {
      const u = new URL(rawHref);
      const m = /\/comments\/[a-z0-9]+\/([^/?#]+)/i.exec(u.pathname || "");
      if (m && m[1]) {
        const words = decodeURIComponent(m[1]).replace(/[_-]+/g, " ").trim();
        if (words.length >= 3) {
          return words.charAt(0).toUpperCase() + words.slice(1);
        }
      }
    } catch (_) {}
    return "";
  }

  function extractPrioritizedMediaTitle(mediaNodes) {
    // Priority 1: Live MediaSession metadata (SoundCloud, YT Music, podcasts, modern web players)
    try {
      const nav = (typeof window.wrappedJSObject !== "undefined" && window.wrappedJSObject && window.wrappedJSObject.navigator)
        ? window.wrappedJSObject.navigator
        : navigator;
      const ms = nav && nav.mediaSession;
      const md = ms && ms.metadata;
      if (md && typeof md.title === "string") {
        const msTitle = cleanTitleText(md.title);
        if (msTitle) return msTitle;
      }
    } catch (_) {}

    // Priority 2: Enclosing post card around the active/playing or primary <video>/<audio>
    try {
      let chosenEl = null;
      for (let i = 0; i < mediaNodes.length; i++) {
        const el = mediaNodes[i];
        if (!el.paused && el.currentTime > 0) {
          chosenEl = el;
          break;
        }
      }
      if (!chosenEl && mediaNodes.length > 0) {
        chosenEl = mediaNodes[0];
      }
      if (chosenEl && typeof chosenEl.closest === "function") {
        const card = chosenEl.closest('shreddit-post, article, [role="article"], [data-testid="tweet"]');
        if (card) {
          const postAttr = cleanTitleText(card.getAttribute && card.getAttribute("post-title"));
          if (postAttr) return postAttr;
          const heading = card.querySelector && card.querySelector('[slot="title"], h1, h2, h3');
          if (heading) {
            const ht = cleanTitleText(heading.textContent);
            if (ht && ht.length >= 3 && ht.length <= 200) return ht;
          }
        }
      }
      // Also check top-level Reddit shreddit-post directly if video lives inside shadow DOM
      const shreddit = document.querySelector && document.querySelector("shreddit-post[post-title]");
      if (shreddit) {
        const attrTitle = cleanTitleText(shreddit.getAttribute("post-title"));
        if (attrTitle) return attrTitle;
      }
    } catch (_) {}

    // Priority 3: Post URL slug if document.title / og:title is a generic site homepage slogan
    const cleanOg = cleanTitleText(ogTitle);
    const cleanPage = cleanTitleText(pageTitle);
    if (!cleanOg && !cleanPage) {
      const slugTitle = extractSlugTitle(location.href || "");
      if (slugTitle) return slugTitle;
    }

    // Priority 4: Cleaned og:title or document.title
    return cleanOg || cleanPage || "";
  }

  const videoElements = [];
  const seenSrcs = new Set();
  const remoteConfigUrls = [];
  const seenRemoteConfigs = new Set();
  const pageOrigin = (() => {
    try { return new URL(location.href).origin; } catch (_) { return ""; }
  })();

  function addRemoteConfigUrl(rawUrl) {
    if (remoteConfigUrls.length >= 4) return;
    const resolved = resolveUrl(rawUrl);
    if (!resolved || seenRemoteConfigs.has(resolved)) return;
    try {
      const parsed = new URL(resolved);
      if (pageOrigin && parsed.origin !== pageOrigin) return;
    } catch (_) {
      return;
    }
    seenRemoteConfigs.add(resolved);
    remoteConfigUrls.push(resolved);
  }

  function manifestStem(rawUrl) {
    try {
      const u = new URL(rawUrl);
      const segs = (u.pathname || "/").split("/").filter(Boolean);
      const dir = segs.length > 1 ? segs.slice(0, -1).join("/") : (segs[0] || "");
      return u.hostname.toLowerCase() + "/" + dir.toLowerCase();
    } catch (_) {
      return String(rawUrl || "").toLowerCase();
    }
  }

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
  const mediaTitle = extractPrioritizedMediaTitle(nodes);

  // Xray-safe runtime JS object walker: discovers decoded multi-quality source arrays and
  // embedded player configs (Vimeo playerConfig, mediaDefinitions, sources, streams, files)
  // using plain index loops only (no .map/.filter/.slice on page-realm objects).
  function walkRuntimeMediaObject(node, depth, visited) {
    if (!node || depth > 6 || videoElements.length >= 28) return;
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
        if (typeof v === "string" && (v.startsWith("http://") || v.startsWith("https://") || v.startsWith("//") || v.startsWith("/"))) {
          const resolvedV = resolveUrl(v);
          if (!resolvedV) continue;
          let isRemoteCfg = false;
          try {
            isRemoteCfg = !!node.remote || resolvedV.toLowerCase().includes("get_media");
          } catch (_) {}
          if (isRemoteCfg && !isAcceptedMediaUrl(resolvedV)) {
            addRemoteConfigUrl(resolvedV);
          } else {
            let qHint = 0;
            try {
              qHint = node.height || node.quality || node.label || node.res || node.resolution || 0;
            } catch (_) {}
            addDiscoveredMedia(resolvedV, qHint, false, primaryDuration, 0, posterUrl);
          }
          break;
        }
      }
    } catch (_) {}

    const childKeys = [
      "mediaDefinitions", "sources", "streams", "qualities", "formats",
      "playlist", "request", "player", "config", "clip", "video", "data",
      "clip_page_config", "playerConfig", "props", "pageProps",
      "flashvars", "mediaList", "hlsSources", "videoSources"
    ];
    let walkedKnownChild = false;
    for (let i = 0; i < childKeys.length && videoElements.length < 28; i++) {
      let child;
      try { child = node[childKeys[i]]; } catch (_) { continue; }
      if (child && typeof child === "object") {
        walkedKnownChild = true;
        walkRuntimeMediaObject(child, depth + 1, visited);
      }
    }
    // Also descend into small dynamic-keyed maps (e.g. playerObjList[embedId])
    if (!walkedKnownChild && depth <= 2) {
      try {
        const ownKeys = Object.keys(node);
        const cap = Math.min(ownKeys.length, 12);
        for (let i = 0; i < cap && videoElements.length < 28; i++) {
          let child;
          try { child = node[ownKeys[i]]; } catch (_) { continue; }
          if (child && typeof child === "object") {
            walkRuntimeMediaObject(child, depth + 1, visited);
          }
        }
      } catch (_) {}
    }
  }

  try {
    const pageWin = (typeof window.wrappedJSObject !== "undefined" && window.wrappedJSObject)
      ? window.wrappedJSObject
      : window;
    const winKeys = Object.keys(pageWin);
    const visited = new Set();
    const interestingKeyRe = /^(?:flashvars|playerObjList|hlsSources|mediaList|playerConfig|player_config|videoConfig|video_config|mediaConfig|streamConfig|vimeo|clip_page_config|videoData|playerData|pageConfig|jwConfig|hlsConfig|__INITIAL_STATE__|__NEXT_DATA__|mediaDefinitions|videoSources|sources|video_info|videoInfo|media_info|stream_info|player_obj|video_obj|hls_)/i;
    for (let i = 0; i < winKeys.length && videoElements.length < 28; i++) {
      const k = winKeys[i];
      if (!interestingKeyRe.test(k)) continue;
      let val;
      try { val = pageWin[k]; } catch (_) { continue; }
      if (val && typeof val === "object" && val !== pageWin) {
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
      const objCandidates = [];
      const objStems = new Set();
      let m;
      while ((m = objRe.exec(unescaped)) !== null && objCandidates.length < 32) {
        const snippet = m[0];
        const rawUrl = m[1];
        let h = 0;
        const qm = /"(?:quality|height|label|res|resolution)"\s*:\s*(?:\[?\s*)?"?([0-9]{3,4})p?"?/i.exec(snippet);
        if (qm) h = parseInt(qm[1], 10) || 0;
        const resolved = resolveUrl(rawUrl);
        if (resolved && isAcceptedMediaUrl(resolved)) {
          objCandidates.push({ url: resolved, height: h });
          if (h === 0) objStems.add(manifestStem(resolved));
        }
      }
      // Guard against demo-dropdown / catalog arrays with >4 unrelated untagged URLs in one <script>
      if (objStems.size <= 4) {
        for (let oi = 0; oi < objCandidates.length && videoElements.length < 28; oi++) {
          addDiscoveredMedia(objCandidates[oi].url, objCandidates[oi].height, false, primaryDuration, 0, posterUrl);
        }
      }

      // 2. Direct manifest URLs embedded inside inline player configs (HLS/DASH/Vimeo playlist.json)
      const manifestRe = /"(https?:\/\/[^"\\]{12,1500}?(?:\.m3u8|\.mpd|\/playlist\.json|\/master\.json)(?:\?[^"\\]*)?)"/gi;
      const rawManifests = [];
      const manifestStems = new Set();
      let mm;
      while ((mm = manifestRe.exec(unescaped)) !== null && rawManifests.length < 32) {
        const resolved = resolveUrl(mm[1]);
        if (resolved && isAcceptedMediaUrl(resolved)) {
          rawManifests.push(resolved);
          manifestStems.add(manifestStem(resolved));
        }
      }
      if (manifestStems.size <= 4) {
        for (let mi = 0; mi < rawManifests.length && videoElements.length < 28; mi++) {
          addDiscoveredMedia(rawManifests[mi], 0, false, primaryDuration, 0, posterUrl);
        }
      }
    }
  } catch (_) {}

  return {
    pageUrl: location.href || "",
    pageTitle,
    ogTitle,
    mediaTitle,
    posterUrl,
    videoElements,
    remoteConfigUrls
  };
})();
