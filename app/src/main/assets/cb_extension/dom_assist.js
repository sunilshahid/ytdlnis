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
    const m = /(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240)p?(?:$|[^0-9])/i.exec(String(raw || ""));
    return m ? parseInt(m[1], 10) || 0 : 0;
  }

  const ogTitleEl = document.querySelector('meta[property="og:title"], meta[name="twitter:title"]');
  const ogImageEl = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
  const pageTitle = safeText(document.title);
  const ogTitle = safeText(ogTitleEl && ogTitleEl.getAttribute("content"));
  let posterUrl = resolveUrl(ogImageEl && ogImageEl.getAttribute("content"));

  const videoElements = [];
  const seenSrcs = new Set();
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

  // Generic inline <script> source list scan for multi-quality HLS/DASH/MP4 players that embed
  // sibling quality URLs in page config JSON (only loads the active quality over network until switched)
  try {
    const scripts = document.getElementsByTagName("script");
    const cap = Math.min(scripts.length, 30);
    const primaryDuration = videoElements.length > 0 ? (videoElements[0].duration || 0) : 0;
    for (let i = 0; i < cap && videoElements.length < 24; i++) {
      const txt = scripts[i].textContent || "";
      if (!txt || txt.length > 384 * 1024) continue;
      if (
        !txt.includes(".m3u8") &&
        !txt.includes(".mpd") &&
        !txt.includes("mediaDefinitions") &&
        !txt.includes("videoUrl")
      ) {
        continue;
      }
      const unescaped = txt.replace(/\\\//g, "/");
      // Match sibling quality+URL pairs inside JSON-like source definitions
      const objRe = /\{[^{}]{10,900}?(?:"(?:videoUrl|video_url|hlsUrl|hls_url|mp4Url|src|file|url)"\s*:\s*"(https?:\/\/[^"]+)")[^{}]{0,400}?\}/g;
      let m;
      while ((m = objRe.exec(unescaped)) !== null && videoElements.length < 24) {
        const snippet = m[0];
        const rawUrl = m[1];
        const resolved = resolveUrl(rawUrl);
        if (!resolved || seenSrcs.has(resolved) || isNoiseMediaUrl(resolved)) continue;
        const lower = resolved.toLowerCase();
        const path = lower.split("?")[0].split("#")[0];
        const isStream =
          path.endsWith(".m3u8") ||
          lower.includes(".m3u8?") ||
          path.endsWith(".mpd") ||
          lower.includes(".mpd?") ||
          /\.(mp4|m4v|webm)$/i.test(path);
        if (!isStream) continue;

        let h = 0;
        const qm = /"(?:quality|height|label|res|resolution)"\s*:\s*"?([0-9]{3,4})p?"?/i.exec(snippet);
        if (qm) h = parseInt(qm[1], 10) || 0;
        if (!h) h = inferHeight(resolved);

        seenSrcs.add(resolved);
        videoElements.push({
          src: resolved,
          isAudio: false,
          width: 0,
          height: h,
          duration: primaryDuration,
          currentTime: 0,
          poster: posterUrl
        });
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
