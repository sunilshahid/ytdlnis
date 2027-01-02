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
    if (directSrc) candidates.push(directSrc);
    const sourceNodes = el.querySelectorAll("source");
    for (let j = 0; j < sourceNodes.length && candidates.length < 4; j++) {
      const sUrl = resolveUrl(sourceNodes[j].src || sourceNodes[j].getAttribute("src"));
      if (sUrl && !candidates.includes(sUrl)) candidates.push(sUrl);
    }

    if (candidates.length === 0) {
      // MSE blob: or uninitialized player — still report dimensions/duration/poster for enrichment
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
          height,
          duration,
          currentTime,
          poster: elPoster
        });
      }
    }
  }

  return {
    pageUrl: location.href || "",
    pageTitle,
    ogTitle,
    posterUrl,
    videoElements
  };
})();
