package com.deniscerri.ytdl.idm.manifest

import com.deniscerri.ytdl.idm.IdmDrmStatus
import java.util.Locale

/**
 * Classifies HLS `#EXT-X-KEY` / `#EXT-X-SESSION-KEY`, DASH `<ContentProtection>`, and YouTube
 * `drmFamilies` into [IdmDrmStatus]. Standard HLS `AES-128` is downloadable (decrypted in-RAM);
 * Widevine, PlayReady, FairPlay, ClearKey, and `SAMPLE-AES` are strictly flagged as blocked.
 */
object IdmDrmClassifier {

    private const val UUID_WIDEVINE = "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"
    private const val UUID_PLAYREADY = "9a04f079-9840-4286-ab92-e65be0885f95"
    private const val UUID_FAIRPLAY = "94ce86fb-07ff-4f43-adb8-93d2fa968ca2"
    private const val UUID_CLEARKEY = "e2719d58-a985-b3c9-781a-b030af78d30e"
    private const val UUID_COMMON_PSSH = "1077efec-c0b2-4d02-ace3-3c1e52e2fb4b"

    fun classifyHlsKey(
        method: String?,
        keyFormat: String? = null,
        uri: String? = null,
    ): IdmDrmStatus {
        val m = method?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (m.isEmpty() || m == "NONE") return IdmDrmStatus.NONE
        val kf = keyFormat?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val u = uri?.trim()?.lowercase(Locale.ROOT).orEmpty()

        if (kf.contains("streamingkeydelivery") || kf.contains("fairplay") || u.startsWith("skd://")) {
            return IdmDrmStatus.DRM_FAIRPLAY
        }
        if (kf.contains(UUID_WIDEVINE) || kf.contains("widevine")) {
            return IdmDrmStatus.DRM_WIDEVINE
        }
        if (kf.contains(UUID_PLAYREADY) || kf.contains("playready")) {
            return IdmDrmStatus.DRM_PLAYREADY
        }
        if (m == "AES-128" && (kf.isEmpty() || kf == "identity")) {
            return IdmDrmStatus.HLS_AES_128
        }
        if (m.startsWith("SAMPLE-AES")) {
            return when {
                kf.contains("widevine") -> IdmDrmStatus.DRM_WIDEVINE
                kf.contains("playready") -> IdmDrmStatus.DRM_PLAYREADY
                kf.contains("fairplay") || kf.contains("streamingkeydelivery") || u.startsWith("skd://") ->
                    IdmDrmStatus.DRM_FAIRPLAY
                else -> IdmDrmStatus.DRM_UNKNOWN
            }
        }
        return IdmDrmStatus.DRM_UNKNOWN
    }

    fun classifyDashContentProtection(
        schemeIdUri: String?,
        value: String? = null,
        defaultKid: String? = null,
    ): IdmDrmStatus {
        val scheme = schemeIdUri?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val v = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (scheme.isEmpty()) return IdmDrmStatus.NONE
        return when {
            scheme.contains(UUID_WIDEVINE) || v.contains("widevine") -> IdmDrmStatus.DRM_WIDEVINE
            scheme.contains(UUID_PLAYREADY) || v.contains("playready") -> IdmDrmStatus.DRM_PLAYREADY
            scheme.contains(UUID_FAIRPLAY) || v.contains("fairplay") -> IdmDrmStatus.DRM_FAIRPLAY
            scheme.contains(UUID_CLEARKEY) || scheme.contains(UUID_COMMON_PSSH) || v.contains("clearkey") ->
                IdmDrmStatus.DRM_UNKNOWN
            scheme.contains("mp4protection") &&
                (!defaultKid.isNullOrBlank() || v.contains("cenc") || v.contains("cbcs") || v.contains("cbc1")) ->
                IdmDrmStatus.DRM_UNKNOWN
            scheme.contains("mp4protection") -> IdmDrmStatus.DRM_UNKNOWN
            else -> IdmDrmStatus.NONE
        }
    }

    fun classifyYoutubeDrmFamilies(drmFamilies: Collection<String>): IdmDrmStatus {
        if (drmFamilies.isEmpty()) return IdmDrmStatus.NONE
        val upper = drmFamilies.map { it.trim().uppercase(Locale.ROOT) }
        return when {
            upper.any { it.contains("WIDEVINE") } -> IdmDrmStatus.DRM_WIDEVINE
            upper.any { it.contains("PLAYREADY") } -> IdmDrmStatus.DRM_PLAYREADY
            upper.any { it.contains("FAIRPLAY") } -> IdmDrmStatus.DRM_FAIRPLAY
            else -> IdmDrmStatus.DRM_UNKNOWN
        }
    }

    fun combine(a: IdmDrmStatus, b: IdmDrmStatus): IdmDrmStatus {
        if (a == IdmDrmStatus.DRM_WIDEVINE || b == IdmDrmStatus.DRM_WIDEVINE) return IdmDrmStatus.DRM_WIDEVINE
        if (a == IdmDrmStatus.DRM_PLAYREADY || b == IdmDrmStatus.DRM_PLAYREADY) return IdmDrmStatus.DRM_PLAYREADY
        if (a == IdmDrmStatus.DRM_FAIRPLAY || b == IdmDrmStatus.DRM_FAIRPLAY) return IdmDrmStatus.DRM_FAIRPLAY
        if (a == IdmDrmStatus.DRM_UNKNOWN || b == IdmDrmStatus.DRM_UNKNOWN) return IdmDrmStatus.DRM_UNKNOWN
        if (a == IdmDrmStatus.HLS_AES_128 || b == IdmDrmStatus.HLS_AES_128) return IdmDrmStatus.HLS_AES_128
        return IdmDrmStatus.NONE
    }

    fun humanLabel(status: IdmDrmStatus): String = when (status) {
        IdmDrmStatus.NONE -> ""
        IdmDrmStatus.HLS_AES_128 -> "AES-128"
        IdmDrmStatus.DRM_WIDEVINE -> "Widevine DRM"
        IdmDrmStatus.DRM_PLAYREADY -> "PlayReady DRM"
        IdmDrmStatus.DRM_FAIRPLAY -> "FairPlay DRM"
        IdmDrmStatus.DRM_UNKNOWN -> "DRM Protected"
    }
}
