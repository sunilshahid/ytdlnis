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
  <img src="https://img.shields.io/badge/Android-7.0%2B-34D399?style=for-the-badge&logo=android&logoColor=white&labelColor=1E2229" alt="Android 7.0+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL%20v3-A78BFA?style=for-the-badge&labelColor=1E2229" alt="GPL v3 License" />
  </a>
</div>

<br>

<div align="center">
  <strong>A privacy-first yt-dlp media downloader, gesture-first video &amp; audio player, karaoke Lyrics Studio, and zero-knowledge encrypted vault for Android.</strong>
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
  <a href="#material-3-expressive--jetpack-compose">Design</a> &nbsp;·&nbsp;
  <a href="#downloader--smart-watch-later-sync">Downloader</a> &nbsp;·&nbsp;
  <a href="#gesture-first-video-player">Video Player</a> &nbsp;·&nbsp;
  <a href="#immersive-audio--lyrics-studio">Lyrics Studio</a> &nbsp;·&nbsp;
  <a href="#zero-knowledge-private-vault">Private Vault</a> &nbsp;·&nbsp;
  <a href="#installation">Install</a> &nbsp;·&nbsp;
  <a href="#tech-stack">Tech Stack</a>
</div>

---

<a id="highlights"></a>
<h2><img src=".github/assets/icons/ic-highlights.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Highlights</h2>

| Pillar | What YTDLnis Extended (`YTDL.Ex`) brings |
| --- | --- |
| **Material 3 Expressive** | Full Jetpack Compose redesign with expressive iconography, segmented settings cards, dynamic color palettes, and searchable settings. |
| **yt-dlp + Smart Sync** | 1,000+ sites, Trusted Home Wi-Fi Watch Later auto-sync, low-lag RAM-aware FFmpeg merging, and automatic subtitle request throttling. |
| **Gesture Video Player** | Translucent floating HUD pills, fingers-only pinch-to-zoom & spot pan, translucent chapter cuts, SponsorBlock, PiP, and native `dav1d` AV1. |
| **Audio & Lyrics Studio** | Dynamic artwork `GlowView`, word-by-word karaoke (LTR, RTL Urdu/Arabic, Devanagari/Hindi), 28+ font gallery, and 60 FPS GPU visualizers. |
| **Zero-Knowledge Vault** | AES-256-GCM + RSA-2048 OAEP direct-to-vault encrypted downloads, biometric unlock, Decoy Vault, panic lock, and foreground-only Vault player. |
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

<a id="material-3-expressive--jetpack-compose"></a>
<h2><img src=".github/assets/icons/ic-design.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Material 3 Expressive &amp; Jetpack Compose</h2>

- **Expressive Bento Hubs &amp; Floating Glass Navigation:** Rebuilt Home, Downloads, Observe Sources, Play Hub, More, Lyrics Studio, Private Vault, and Settings in Jetpack Compose with organic Material 3 Expressive Bento tiles and a floating translucent navigation pill.
- **Segmented M3E Settings with Search:** Grouped expressive cards with dedicated iconography and instant full-text Settings Search indexing across every preference.
- **Dynamic Color &amp; Custom Palettes:** Supports Material You dynamic wallpaper theming, OLED dark surfaces, and expressive tonal accents.
- **Enhanced Incognito Mode:** Masks app previews in Android Recents (`FLAG_SECURE`) while active, and automatically clears home search URLs and results the moment Incognito is turned off.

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
- **Persistent YouTube Session Auto-Healing &amp; PO Tokens:** Off-screen session maintenance rotates short-lived cookies (`__Secure-1PSIDTS` / `__Secure-3PSIDTS`) and coordinates PO tokens with zero GMS or MicroG dependency.
- **In-App GitHub Updater:** Check and update directly from this repository's [Releases](https://github.com/sunilshahid/ytdlnis/releases).

<div align="center">
  <img src="screenshots/m3e_home_result.png" width="28%" alt="Home Link Preview" />&nbsp;&nbsp;
  <img src="screenshots/m3e_download_sheet.png" width="28%" alt="Download Configuration Sheet" />
</div>

---

<a id="gesture-first-video-player"></a>
<h2><img src=".github/assets/icons/ic-video.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Gesture-First Video Player</h2>

- **Sleek Translucent HUD Pills:** Minimal, borderless dark-glass capsules at top-center for **Volume** (exact hardware volume steps), **Brightness** (`1%–100%`), **±10s Double-Tap Skip**, **Swipe Seek**, and **Hold-to-Speed** (`0.25x–4x` compact tick strip that smoothly collapses into a tidy `2x` pill).
- **Fingers-Only Pinch-to-Zoom &amp; Spot Pan:** Pinch anywhere to zoom up to `5x` and pan freely, with an auto-hiding top zoom pill (`− / + / Center / Reset`), one-tap **Fit / Zoom / Fill** resize toggle, and system-edge exclusion so status-bar swipes never trigger accidental brightness/volume changes.
- **Viewport-Mounted Subtitles:** Captions stay cleanly centered inside the visible viewport with customizable presets, colors, opacity, and font scaling — never cropped even when zoomed in.
- **Chapters &amp; SponsorBlock:** Soft translucent chapter cuts on the scrubber bar, live or thumbnail scrub previews, automatic SponsorBlock skipping with an **Undo** pill, and a stationary ReVanced-style manual skip button.
- **Smart Resume, Persistent Timer &amp; Quiet Background Play:**
  - Automatically remembers playback position with a 2-second **Resume** banner on reopen.
  - Tap the duration pill to toggle persistent remaining time (`-MM:SS`) across videos.
  - Picture-in-Picture support, native **dav1d AV1** software decoding, and gated video notifications (stays completely silent unless Background Play is turned on and you leave the player).

---

<a id="immersive-audio--lyrics-studio"></a>
<h2><img src=".github/assets/icons/ic-lyrics.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Immersive Audio &amp; Lyrics Studio</h2>

- **Now Playing Experience:** Real-time dominant artwork lighting (`GlowView`), springy swipe-to-skip track gestures, dockable floating mini player backed by `MediaSessionService`, and a detailed **Track Info** sheet displaying container, codec, bitrate, sample rate, file size, and path.
- **Accurate Word-Synced &amp; Karaoke Lyrics:**
  - True multi-word timing detection across TTML, LRC (inline angle &amp; bracket timestamps), WebVTT, and ASS karaoke files, plus intelligent estimated sync.
  - **Multilingual Craft:** Native right-to-left layout and inverted gradient wipe for **Urdu, Arabic, Persian, and Hebrew**; refined syllable timing and matra-safe wave animation for **Hindi (Devanagari)**; and full-screen **Romanization** for Japanese, Korean, and Chinese.
- **Multi-Provider Search &amp; Embedded Tag Reader:** Searches **BetterLyrics**, **LyricsPlus**, **LRCLIB**, and **YouTube captions** with customizable priority, alongside universal embedded tag extraction (`ID3 USLT/SYLT`, `MP4 ©lyr`, `FLAC`, and raw `Ogg/Opus` demuxing).
- **Lyrics Studio, Floating Overlay &amp; OLED AOD:**
  - **Visual Font Gallery &amp; Theming:** Browse curated fonts (including Devanagari-ready families), color gradients, active lyric vertical placement (*Near Top*, *Upper-Mid*, *Center*, *Lower-Mid*), display modes, and word transitions.
  - **Floating Lyric Card &amp; OLED Lockscreen AOD:** Launch a floating lyric overlay over any app or turn on OLED Always-On Display lyrics with a drag-and-resize **AOD Layout Editor** (clock, weather, and lyrics).
  - **Live 60 FPS GPU Visualizers:** Lightweight Canvas-rendered modes including **Starlight** (3-layer parallax sky + shooting stars), **Liquid Beads / Tide Pearls** (layered translucent water waves with glowing crest beads), **Nebula Mist**, and more.

<div align="center">
  <img src="screenshots/m3e_audio_player.png" width="28%" alt="Audio Player" />&nbsp;&nbsp;
  <img src="screenshots/m3e_home_mini_player.png" width="28%" alt="Floating Mini Player" />&nbsp;&nbsp;
  <img src="screenshots/m3e_lyrics_studio.png" width="28%" alt="Lyrics Studio Hub" />
</div>

---

<a id="zero-knowledge-private-vault"></a>
<h2><img src=".github/assets/icons/ic-vault.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Zero-Knowledge Private Vault</h2>

- **Hybrid Cryptographic Storage:** Encrypts media chunks on-the-fly with **AES-256-GCM** (64 KiB authenticated chunks) and seals locked background Direct-to-Vault downloads using **RSA-2048 OAEP (SHA-256 / MGF1-SHA256)** so master keys never touch RAM while locked and plaintext never touches disk.
- **In-Memory Streaming Decryption:** Plays encrypted videos and audio straight from memory with zero temporary plaintext files.
- **Hardware-Backed Defense:** Biometric unlock bound to Android Keystore `CryptoObject`, believable **Decoy Vault** on secondary PIN, configurable failed-attempt **Auto-Wipe**, `FLAG_SECURE` screen-capture blocking, and instant panic lock + blackout veil on screen-off or Recents.
- **Dedicated Foreground-Only Vault Player:** Shares the same gesture engine, sleek translucent HUD pills, fingers-only pinch zoom, resize toggle, resume banner, persistent timer, and gallery prev/next playlist navigation — with zero `MediaSession`, zero notifications, and zero background leaks.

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
3. Tap the APK on your Android device (**Android 7.0 / API 24+**), allow *Install unknown apps* if prompted, and install.

---

<a id="tech-stack"></a>
<h2><img src=".github/assets/icons/ic-tech.svg" width="28" height="28" align="absmiddle" alt="" />&nbsp; Tech Stack</h2>

- **Language:** Kotlin &amp; C++ (JNI)
- **UI:** Jetpack Compose + Material 3 Expressive (`material3`)
- **Media Engine:** AndroidX Media3 / ExoPlayer + vendored native [VideoLAN dav1d](https://code.videolan.org/videolan/dav1d) AV1 decoder
- **Extraction &amp; Muxing:** [yt-dlp](https://github.com/yt-dlp/yt-dlp), [youtubedl-android](https://github.com/yausername/youtubedl-android), FFmpeg, &amp; [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)
- **Storage &amp; Background Work:** Room (SQLite), AndroidX WorkManager, &amp; SharedPreferences
- **Vault Security:** Android Keystore, BiometricPrompt `CryptoObject`, AES-256-GCM, &amp; RSA-2048 OAEP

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
