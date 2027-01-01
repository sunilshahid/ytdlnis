<div align="center">
  <img src=".github/assets/banner.svg" width="100%" alt="YTDLnis Extended (YTDL.Ex) — Material 3 Expressive" />
</div>

<br>

<div align="center">
  <a href="https://github.com/sunilshahid/ytdlnis/releases/latest">
    <img src="https://img.shields.io/github/v/release/sunilshahid/ytdlnis?style=for-the-badge&color=22C55E&labelColor=1E2229&label=Release" alt="Latest Release" />
  </a>
  <a href="https://github.com/sunilshahid/ytdlnis/stargazers">
    <img src="https://img.shields.io/github/stars/sunilshahid/ytdlnis?style=for-the-badge&color=818CF8&labelColor=1E2229" alt="GitHub Stars" />
  </a>
  <a href="https://github.com/sunilshahid/ytdlnis/network/members">
    <img src="https://img.shields.io/github/forks/sunilshahid/ytdlnis?style=for-the-badge&color=38BDF8&labelColor=1E2229" alt="GitHub Forks" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-34D399?style=for-the-badge&logo=android&logoColor=white&labelColor=1E2229" alt="Android 8.0+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL%20v3-A78BFA?style=for-the-badge&labelColor=1E2229" alt="GPL v3 License" />
  </a>
</div>

<br>

<div align="center">
  <strong>A privacy-first yt-dlp media downloader, isolated GeckoView Confidential Browser, gesture-first video &amp; audiophile player, karaoke Lyrics Studio, and zero-knowledge encrypted vault for Android.</strong>
  <br>
  <em>Reimagined in Jetpack Compose &amp; Material 3 Expressive — forked and extended from <a href="https://github.com/deniscerri/ytdlnis">YTDLnis</a> by Denis Çerri.</em>
</div>

<br>

<div align="center">
  <img src=".github/assets/pills/pill-kotlin.svg" alt="Native Kotlin" />&nbsp;
  <img src=".github/assets/pills/pill-compose.svg" alt="Jetpack Compose" />&nbsp;
  <img src=".github/assets/pills/pill-m3e.svg" alt="Material 3 Expressive" />&nbsp;
  <img src=".github/assets/pills/pill-privacy.svg" alt="Zero Trackers" />&nbsp;
  <img src=".github/assets/pills/pill-oss.svg" alt="GPL-3.0 Open Source" />
</div>

<br>

<div align="center">
  <a href="#highlights">Highlights</a> &nbsp;·&nbsp;
  <a href="#screenshots">Screenshots</a> &nbsp;·&nbsp;
  <a href="#material-3-expressive--customization-studio">Customization</a> &nbsp;·&nbsp;
  <a href="#downloader--smart-watch-later-sync">Downloader</a> &nbsp;·&nbsp;
  <a href="#confidential-private-browser">Private Browser</a> &nbsp;·&nbsp;
  <a href="#gesture-first-video-player">Video Player</a> &nbsp;·&nbsp;
  <a href="#immersive-audio-equalizer--lyrics-studio">Audio &amp; Lyrics</a> &nbsp;·&nbsp;
  <a href="#zero-knowledge-private-vault">Private Vault</a> &nbsp;·&nbsp;
  <a href="#installation">Install</a> &nbsp;·&nbsp;
  <a href="#tech-stack">Tech Stack</a>
</div>

---

<a id="highlights"></a>
<h2><img src=".github/assets/icons/ic-highlights.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Highlights</h2>

| Pillar | What YTDLnis Extended (`YTDL.Ex`) brings |
| --- | --- |
| **M3E Customization Studio** | Full Jetpack Compose redesign with 5 Quick Looks, 5 Navigation Dock styles, custom Back/Header/Card/Icon surfaces, 10 animated Seekbar styles, 7 morphing playheads, and JSON theme export/import. |
| **Confidential Browser** | Isolated `:cb` process running GMS-free Mozilla GeckoView 162 with Fire Burn wipe, Fireproof sessions, VPN Kill-Switch, dFPI cookie partition isolation, `.xpi` Extensions, and zero-disk Vault piping. |
| **yt-dlp + Smart Sync** | 1,000+ sites, Trusted Home Wi-Fi Watch Later auto-sync, clear bot-detection/cookie banners, RAM-aware FFmpeg merging, and automatic subtitle request throttling. |
| **Gesture Video Player** | Translucent floating HUD pills, fingers-only pinch-to-zoom &amp; pan, M3E SponsorBlock capsules, Media3 Media Info sheet, dedicated 10-band Video EQ, PiP, and native `dav1d` AV1. |
| **Audio, EQ &amp; Lyrics Studio** | 10-band M3E Equalizer with 512-pt live FFT &amp; Auto-Preamp, morphing Queue, spinning Vinyl/Scallop artwork, OKLCH karaoke lyrics (LTR, RTL Urdu/Arabic, Hindi), and 60 FPS GPU visualizers + OLED AOD. |
| **Zero-Knowledge Vault** | AES-256-GCM + RSA-2048 OAEP zero-disk downloads, RAM-only concurrent HLS prefetcher, RAM-only Repair/Remux, isolated Vault EQ &amp; Seekbar settings, Decoy Vault, and foreground-only Vault player. |
| **Side-by-Side Package** | Distinct package ID (`com.deniscerri.ytdl.extended`) installs cleanly alongside official YTDLnis (`com.deniscerri.ytdl`) with zero conflicts. |

---

<a id="screenshots"></a>
<h2><img src=".github/assets/icons/ic-screenshots.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Screenshots</h2>

<div align="center">
  <img src="screenshots/m3e_home_mini_player.png" width="23%" alt="Home & Floating Mini Player" />&nbsp;
  <img src="screenshots/m3e_home_result.png" width="23%" alt="Quick Video & Audio Fetch" />&nbsp;
  <img src="screenshots/m3e_download_sheet.png" width="23%" alt="Expressive Download Sheet" />&nbsp;
  <img src="screenshots/m3e_more_bento.png" width="23%" alt="Material 3 Expressive More Hub" />
</div>

<br>

<div align="center">
  <img src="screenshots/m3e_settings_bento.png" width="23%" alt="Material 3 Expressive Settings Hub" />&nbsp;
  <img src="screenshots/m3e_audio_player.png" width="23%" alt="Audio Player with Dynamic Glow" />&nbsp;
  <img src="screenshots/m3e_lyrics_studio.png" width="23%" alt="Lyrics Studio, Visualizers & AOD" />&nbsp;
  <img src="screenshots/m3e_device_files.png" width="23%" alt="Device Files Folder Browser" />
</div>

---

<a id="material-3-expressive--customization-studio"></a>
<h2><img src=".github/assets/icons/ic-design.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Material 3 Expressive &amp; Super Customization Studio</h2>

- **Super Customization Studio (*Settings → Appearance*):**
  - **5 One-Tap Quick Looks:** Switch instantly between *Liquid Glass*, *Pure M3E*, *Frosted Minimal*, *OLED Pro*, and *Classic Clean*.
  - **5 Navigation Dock Styles:** Choose *Liquid Glass Pill*, *Clean Frosted Icon Pill* (evenly spaced crisp icons), *Material 3 Expressive Pill*, *Minimal Dot*, or *Classic Edge-to-Edge Bar*, with customizable **Dock Labels**, **Active Tab Indicators** (*Gliding Pill*, *M3E Morph Badge*, *Underline Glow*, *Icon Fill Only*), **Dock Height/Size**, and **Auto-Hide on Scroll**.
  - **Buttons, Back Arrow &amp; Header Studio:** Mix and match **Button Surfaces** (*Liquid Glass*, *Soft Tonal*, *Crisp Outline*, *Minimal Bare*, *Elevated Card*), **Button Shapes** (*Circle*, *Squircle*, *Rounded Square*, *M3E Cookie*), **Back Arrow Styles** (*Classic*, *Chevron*, *Bold M3E*, *Long Tail*), **Top Header Bar**, **Icon Themes**, **Card Surfaces**, **Corner Roundness**, and a live **Glass Intensity** slider.
  - **Theme Export / Import:** Share or back up your entire non-private visual configuration as a single JSON preset code.
- **Seekbar Style Studio:** Customize Audio Player, Video Player, and Private Vault independently with **10 animated track styles** (*Squiggly Wave*, *Sleek Capsule*, *Liquid Glow*, *Waveform Bars*, *Elastic Spring*, *Heartbeat Pulse*, *Dotted Bead Trail*, *Comet Trail*, *Twin Ribbon*, *Segmented Steps*), **7 playhead shapes** (including continuous vertex-morphing **M3E Morph**, *Clover*, *Star*, *Halo*, *Pill*, *Dot*, *None*), and **Custom Seekbar Colors** (*App Theme*, *Auto Art*, or 10 curated swatches).
- **Expressive Bento Hubs &amp; Searchable Settings:** Segmented Material 3 Expressive Settings with instant full-text search, Material You / custom palette maker, OLED &amp; Dusk themes, smooth **List ↔ Grid** morphing transitions, and `FLAG_SECURE` Incognito Mode.

<div align="center">
  <img src="screenshots/m3e_more_bento.png" width="28%" alt="More Bento Hub" />&nbsp;&nbsp;
  <img src="screenshots/m3e_settings_bento.png" width="28%" alt="Settings Bento Hub" />
</div>

---

<a id="downloader--smart-watch-later-sync"></a>
<h2><img src=".github/assets/icons/ic-downloader.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Downloader &amp; Smart Watch Later Sync</h2>

- **Full `yt-dlp` Engine (1,000+ Sites):** Format selection, playlists, multi-audio tracks, embedded metadata/thumbnails, SponsorBlock segment handling, video trimming, chapter splitting, custom command templates, and a built-in Linux terminal.
- **Smart Observe Sources &amp; Watch Later Auto-Sync:**
  - Lightweight `yt-dlp --flat-playlist` Watch Later diffing using your YouTube cookies — remembers your existing backlog and downloads only newly added videos without re-downloading items you later remove.
  - **Trusted Home Wi-Fi &amp; Unmetered Guards:** Schedule via Android `WorkManager` (`NetworkType.UNMETERED`) and optionally lock sync to your saved Home Wi-Fi SSID/BSSID, routing new downloads straight to **Downloads** or **Private Vault**.
- **Smooth, Device-Friendly Merging:** Runs `yt-dlp`/FFmpeg at background priority (`nice +10`) with RAM-aware thread capping (`--ppa ffmpeg:-threads`), off-main-thread buffered file moves, and throttled progress/database updates so older phones stay responsive during heavy muxing.
- **Automatic Subtitle Throttling:** Configurable **Subtitle request delay** (`--sleep-subtitles` &amp; `--sleep-requests`) under *Settings → Processing → Video* to avoid YouTube `429 Too Many Requests` errors when grabbing multiple subtitle languages.
- **Persistent YouTube Session Auto-Healing, PO Tokens &amp; Clear Bot-Check UX:** Off-screen session maintenance rotates short-lived cookies (`__Secure-1PSIDTS` / `__Secure-3PSIDTS`), coordinates `DATASYNC_ID`-bound PO tokens with zero GMS/MicroG dependency, and surfaces clean top error banners with 1-tap **Use Cookies** when YouTube requests sign-in verification.
- **In-App GitHub Updater:** Check and update directly from this repository's [Releases](https://github.com/sunilshahid/ytdlnis/releases).

<div align="center">
  <img src="screenshots/m3e_home_result.png" width="28%" alt="Home Link Preview" />&nbsp;&nbsp;
  <img src="screenshots/m3e_download_sheet.png" width="28%" alt="Download Configuration Sheet" />
</div>

---

<a id="confidential-private-browser"></a>
<h2><img src=".github/assets/icons/ic-vault.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Confidential (Private) Browser</h2>

- **Isolated Mozilla GeckoView 162 (`:cb` Process):** Runs GMS-free GeckoView in a dedicated Android process with per-slot isolated profiles, strict Enhanced Tracking Protection, Total Cookie Protection (dFPI partition-isolated cookies), Query Parameter Stripping, Local Network Access blocking, HTTPS-Only mode, Global Privacy Control, DNS-over-HTTPS (DoH), Cookie Banner Auto-Reject, and WebRTC leak protection.
- **Vault-Linked or Standalone Encryption:** Unlocks seamlessly with your Private Vault over a non-exported, UID-verified RAM-only Binder bridge (with automatic Vault lock-on-death) or via a standalone Argon2id password with BIP-39 recovery phrase. Settings, pinned sites, and Fireproof sessions are encrypted with AES-256-GCM.
- **Fire Burn, Fireproof Sessions &amp; VPN Kill-Switch:** 1-tap **Fire** wipe with a rising flame animation (plus 0 ms instant snatch wipe), opt-in encrypted Fireproof sessions for trusted sites, and an optional VPN pre-launch gate &amp; live Kill-Switch that immediately aborts active tabs and media fetches if your VPN drops.
- **Extensions &amp; Zero-Disk Download Sheet:** Install privacy `.xpi` extensions (*uBlock Origin*, *Privacy Badger*, *Dark Reader*, *SponsorBlock*, *Decentraleyes*, or custom HTTPS `.xpi`) with interactive permission review, and fetch media with RAM-only `yt-dlp` metadata, segmented **Video / Audio**, **Vault / Normal**, and **Tab / None / App** domain-scoped cookie controls.

---

<a id="gesture-first-video-player"></a>
<h2><img src=".github/assets/icons/ic-video.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Gesture-First Video Player</h2>

- **Sleek Translucent HUD Pills:** Minimal, borderless dark-glass capsules at top-center for **Volume** (exact hardware volume steps), **Brightness** (`1%–100%`), **±10s Double-Tap Skip**, **Swipe Seek**, and **Hold-to-Speed** (`0.25x–4x` compact tick strip that smoothly collapses into a tidy `2x` pill).
- **Fingers-Only Pinch-to-Zoom &amp; Spot Pan:** Pinch anywhere to zoom up to `5x` and pan freely, with an auto-hiding top zoom pill (`− / + / Center / Reset`), one-tap **Fit / Zoom / Fill** resize toggle, and system-edge exclusion so status-bar swipes never trigger accidental brightness/volume changes.
- **Viewport-Mounted Subtitles:** Captions stay cleanly centered inside the visible viewport with customizable presets, colors, opacity, and font scaling — never cropped even when zoomed in.
- **M3E Seekbar, Chapters &amp; SponsorBlock:** Animated Material 3 Expressive seekbar styles with custom color selection, soft rounded chapter gaps, rounded M3E SponsorBlock capsules (`SRC_ATOP` coloring on played waves), live or thumbnail scrub previews, automatic SponsorBlock skipping with a lifted **Undo** pill, and configurable **Highlight** button behavior (*Off* or *10s auto-fade*).
- **Dedicated Video Equalizer &amp; Media3 Info Sheet:** Built-in 10-band Video Equalizer (independent from Audio &amp; Vault EQ profiles) and a unified **Media Info** sheet backed by Media3 extractors showing exact container, video/audio codecs (including AV1, WebM, Opus, fMP4), resolution, framerate, bitrate, sample rate, and duration.
- **Smart Resume, Persistent Timer &amp; Quiet Background Play:**
  - Automatically remembers playback position with a 2-second **Resume** banner on reopen.
  - Tap the duration pill to toggle persistent remaining time (`-MM:SS`) across videos.
  - Picture-in-Picture support, native **dav1d AV1** software decoding, and gated video notifications (stays completely silent unless Background Play is turned on and you leave the player).

---

<a id="immersive-audio-equalizer--lyrics-studio"></a>
<h2><img src=".github/assets/icons/ic-lyrics.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Immersive Audio, Equalizer &amp; Lyrics Studio</h2>

- **Adaptive Now Playing &amp; Morphing Queue:** Real-time dominant artwork lighting (*Artwork Glow*, *Mesh Wash*, or *Pure OLED*), customizable artwork shapes (*Rounded*, spinning *Vinyl Disc*, *M3E Scallop*), adaptive landscape side-by-side layout, springy swipe-to-skip gestures, customizable floating Mini-Player (*Floating Card*, *Glass Capsule*, *Classic Bar*), a **YouTube-Music-style morphing Queue sheet** with continuous glide drag-to-reorder &amp; edge auto-scroll, and a unified **Media Info** sheet.
- **10-Band Audiophile Equalizer &amp; Live FFT:** Independent profiles for Audio, Video, and Private Vault featuring a touch-to-drag frequency spline with a **512-pt real-time smooth FFT spectrum**, **Auto-Preamp + Soft Limiter** (anti-clipping), **Smooth Linked Band Dragging**, **Bass Boost**, **Stereo Balance**, **Headphone Crossfeed**, **Hold-to-Bypass &amp; A/B Compare**, custom presets, and **Per-Device Auto-Switching** (Speaker / Wired / USB / Bluetooth).
- **Accurate Word-Synced &amp; OKLCH Karaoke Lyrics:**
  - True multi-word timing detection across TTML, LRC (inline angle &amp; bracket timestamps), WebVTT, and ASS karaoke files, plus intelligent estimated sync.
  - **OKLCH Gradient Engine &amp; 2–5 Stop Builder:** Pure-Kotlin OKLCH + GPU shader engine with 5 animated gradient modes (*Stream Ribbon OKLCH*, *Aurora Drift*, *Specular Prism*, *Beat Ambient*, *Iridescent Foil*), crisp internal kinetic word lighting, **Previous Word Fade**, and inter-line spacing presets.
  - **Multilingual Craft:** Native right-to-left layout and inverted gradient wipe for **Urdu, Arabic, Persian, and Hebrew**; refined syllable timing and matra-safe wave animation for **Hindi (Devanagari)**; and full-screen **Romanization** (including **AOD Romanisation**) for Japanese, Korean, and Chinese.
- **Multi-Provider Search &amp; Embedded Tag Reader:** Searches **BetterLyrics**, **LyricsPlus**, **LRCLIB**, and **YouTube captions** with customizable priority, alongside universal embedded tag extraction (`ID3 USLT/SYLT`, `MP4 ©lyr`, `FLAC`, and raw `Ogg/Opus` demuxing).
- **Lyrics Studio, Floating Overlay &amp; OLED AOD:**
  - **Visual Font Gallery &amp; Theming:** Browse 28+ curated fonts (including Devanagari-ready families), color gradients, active lyric vertical placement (*Near Top*, *Upper-Mid*, *Center*, *Lower-Mid*), display modes, and word transitions.
  - **Floating Lyric Card &amp; OLED Lockscreen AOD:** Launch a floating lyric overlay over any app or turn on OLED Always-On Display lyrics with a drag-and-resize **AOD Layout Editor** (clock, weather, and lyrics).
  - **Live 60 FPS GPU Visualizers:** Lightweight Canvas-rendered modes including **Starlight**, **Liquid Beads / Tide Pearls**, **Nebula Mist**, and more with a dedicated **Visualizer Brightness** slider.

<div align="center">
  <img src="screenshots/m3e_audio_player.png" width="28%" alt="Audio Player" />&nbsp;&nbsp;
  <img src="screenshots/m3e_home_mini_player.png" width="28%" alt="Floating Mini Player" />&nbsp;&nbsp;
  <img src="screenshots/m3e_lyrics_studio.png" width="28%" alt="Lyrics Studio Hub" />
</div>

---

<a id="zero-knowledge-private-vault"></a>
<h2><img src=".github/assets/icons/ic-vault.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Zero-Knowledge Private Vault</h2>

- **Hybrid Cryptographic Storage &amp; V5 Zero-Disk Streaming:** Encrypts media chunks on-the-fly with **AES-256-GCM** (64 KiB authenticated chunks) and seals locked background Direct-to-Vault downloads using **RSA-2048 OAEP (SHA-256 / MGF1-SHA256)** with `FileObserver` scratch-file enforcement so master keys never touch RAM while locked and plaintext never touches disk.
- **RAM-Only Concurrent HLS Downloads &amp; Video Repair:** Bounded RAM sliding-window concurrent HLS prefetcher (`os.pipe()` straight into FFmpeg → AES-256-GCM ingest) plus a zero-disk **Repair / Remux video** tool in the Vault 3-dot menu for rebuilding malformed fMP4/MKV headers in memory with Media3 playback verification.
- **In-Memory Streaming Decryption &amp; Fast Unlocks:** Plays encrypted videos straight from RAM with zero temporary plaintext files, backed by a bounded session-scoped lazy `VaultThumbnailCache` (`RGB_565`, pixel-zeroed on lock) and smooth List ↔ Grid gallery morphing.
- **Hardware-Backed Defense:** Biometric unlock bound to Android Keystore `CryptoObject`, believable **Decoy Vault** on secondary PIN, reboot-safe lockout cooldowns, configurable failed-attempt **Auto-Wipe**, `FLAG_SECURE` screen-capture blocking, and instant panic lock + blackout veil on screen-off or Recents.
- **Dedicated Foreground-Only Vault Player:** Shares the gesture engine, translucent HUD pills, pinch zoom, RAM-only Media3 **Info** sheet, isolated encrypted **10-band Equalizer** &amp; **Seekbar Style / Auto-Art Color** preferences, and configurable **End-of-Video** behavior (*Exit to Vault* or *Auto-Play Next* with optional 3s countdown) — with zero `MediaSession`, zero notifications, and zero public preference leaks.

---

<a id="device-files--media-hub"></a>
<h2><img src=".github/assets/icons/ic-files.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Device Files &amp; Media Hub</h2>

- **Deep Media Scanner:** Combines fast `MediaStore` queries with recursive filesystem scanning so formats often skipped by Android galleries (`.mkv`, `.opus`, `.ogg`) always appear.
- **Folder Tree &amp; Batch Controls:** Browse by directory or unified library; multi-select items to play, enqueue, favorite, move into the encrypted Private Vault, or delete.
- **Smart Deleted-File Awareness:** Files removed from storage or Play Home stay visibly greyed out in Downloads history (with vault-move disabled) so your download log stays accurate without dead items cluttering the player.

<div align="center">
  <img src="screenshots/m3e_device_files.png" width="28%" alt="Device Files Folder Browser" />
</div>

---

<a id="installation"></a>
<h2><img src=".github/assets/icons/ic-install.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Co-Existence &amp; Installation</h2>

> [!TIP]
> **Install Side-by-Side with Official YTDLnis**  
> YTDLnis Extended uses the standalone package ID `com.deniscerri.ytdl.extended`, so it co-exists cleanly alongside official YTDLnis (`com.deniscerri.ytdl`) without overwriting settings or downloads.

1. Open the latest release on the [**Releases**](https://github.com/sunilshahid/ytdlnis/releases/latest) page.
2. Download `YTDLnis-Extended-*-universal-release-github.apk`.
3. Tap the APK on your Android device (**Android 8.0 / API 26+, `arm64-v8a`**), allow *Install unknown apps* if prompted, and install.

---

<a id="tech-stack"></a>
<h2><img src=".github/assets/icons/ic-tech.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Tech Stack</h2>

- **Language:** Kotlin &amp; C++ (JNI)
- **UI:** Jetpack Compose + Material 3 Expressive (`material3`)
- **Media Engine:** AndroidX Media3 `1.11.1` / ExoPlayer + vendored native [VideoLAN dav1d](https://code.videolan.org/videolan/dav1d) AV1 decoder
- **Private Browser:** GMS-free [Mozilla GeckoView 162](https://firefox-source-docs.mozilla.org/mobile/android/geckoview/) (`:cb` isolated process) + WebExtension bridge
- **Extraction &amp; Muxing:** [yt-dlp](https://github.com/yt-dlp/yt-dlp), [youtubedl-android](https://github.com/yausername/youtubedl-android), FFmpeg `9.0.2`, Python `3.14`, aria2c, &amp; [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)
- **Storage &amp; Background Work:** Room (SQLite), AndroidX WorkManager, &amp; SharedPreferences
- **Vault Security:** Android Keystore, BiometricPrompt `CryptoObject`, Argon2id, AES-256-GCM, &amp; RSA-2048 OAEP

---

<a id="contributing"></a>
<h2><img src=".github/assets/icons/ic-contributing.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Contributing</h2>

Contributions, bug reports, and feature ideas are always welcome.

- **Issues:** Open an [Issue](https://github.com/sunilshahid/ytdlnis/issues) with steps to reproduce, Android version, and logs if you hit a bug.
- **Pull Requests:** Fork the repository, create a focused branch, follow the existing Material 3 Expressive &amp; Jetpack Compose style, and open a PR.

---

<a id="credits--license"></a>
<h2><img src=".github/assets/icons/ic-credits.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Credits &amp; License</h2>

YTDLnis Extended stands on the shoulders of an extraordinary open-source community:

- **[Denis Çerri](https://github.com/deniscerri)** — Creator and lead maintainer of the original [YTDLnis](https://github.com/deniscerri/ytdlnis).
- **[yt-dlp Team](https://github.com/yt-dlp/yt-dlp)** &amp; **[youtubedl-android](https://github.com/yausername/youtubedl-android)** — Core media extraction and Android binary packaging.
- **[Team NewPipe](https://github.com/TeamNewPipe/NewPipeExtractor)** — Fast stream extraction and metadata parsing.
- **[VideoLAN / dav1d](https://code.videolan.org/videolan/dav1d)** — High-efficiency native AV1 video decoding.
- **[JunkFood02 / Seal](https://github.com/JunkFood02/Seal)** &amp; **[decipher3114](https://github.com/decipher3114)** — Material You inspiration and original application icon design.
- **[LRCLIB](https://lrclib.net)**, **BetterLyrics**, &amp; **LyricsPlus** — Open synchronized music lyrics ecosystems.

Licensed under the **GNU General Public License v3.0 (GPLv3)** — see [LICENSE](LICENSE) for full details.
