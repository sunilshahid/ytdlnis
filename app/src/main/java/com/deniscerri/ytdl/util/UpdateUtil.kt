package com.deniscerri.ytdl.util

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.BuildConfig
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.core.packages.PackageBase.Companion.sharedClient
import com.deniscerri.ytdl.database.models.GithubRelease
import com.deniscerri.ytdl.database.models.GithubReleaseAsset
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException


class UpdateUtil(var context: Context) {
    private val tag = "UpdateUtil"
    private val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

    private val channelMap = mapOf(
        Pair<String, RuntimeManager.UpdateChannel>("stable", RuntimeManager.UpdateChannel.STABLE),
        Pair<String, RuntimeManager.UpdateChannel>("nightly", RuntimeManager.UpdateChannel.NIGHTLY),
        Pair<String, RuntimeManager.UpdateChannel>("master", RuntimeManager.UpdateChannel.MASTER)
    )

    private data class ParsedVersion(
        val parts: List<Int>,
        val isPrerelease: Boolean,
    ) : Comparable<ParsedVersion> {
        override fun compareTo(other: ParsedVersion): Int {
            val maxLen = maxOf(parts.size, other.parts.size)
            for (i in 0 until maxLen) {
                val a = parts.getOrElse(i) { 0 }
                val b = other.parts.getOrElse(i) { 0 }
                if (a != b) return a.compareTo(b)
            }
            // Same numeric version: stable (false) > prerelease (true)
            return when {
                isPrerelease == other.isPrerelease -> 0
                isPrerelease -> -1
                else -> 1
            }
        }
    }

    private fun parseVersion(raw: String, prereleaseHint: Boolean = false): ParsedVersion? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val match = SEMVER_REGEX.find(cleaned) ?: return null
        val nums = match.groupValues[1]
            .split(".")
            .mapNotNull { it.toIntOrNull() }
        if (nums.isEmpty()) return null
        val isPre = prereleaseHint ||
            cleaned.contains("beta", ignoreCase = true) ||
            cleaned.contains("alpha", ignoreCase = true) ||
            cleaned.contains("-rc", ignoreCase = true) ||
            cleaned.contains(".rc", ignoreCase = true)
        return ParsedVersion(nums, isPre)
    }

    private fun fetchGithubReleasesResult(): Result<List<GithubRelease>> {
        var conn: HttpURLConnection? = null
        return try {
            val req = URL(APP_RELEASES_URL)
            conn = (req.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", APP_USER_AGENT)
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val myType = object : TypeToken<List<GithubRelease>>() {}.type
                val parsed: List<GithubRelease>? = InputStreamReader(conn.inputStream).use { reader ->
                    Gson().fromJson(reader, myType)
                }
                val normalized = parsed.orEmpty()
                    .filterNot { it.draft }
                    .map { rel ->
                        @Suppress("USELESS_CAST")
                        rel.copy(
                            html_url = (rel.html_url as String?).orEmpty(),
                            tag_name = (rel.tag_name as String?).orEmpty(),
                            body = (rel.body as String?).orEmpty(),
                            assets = (rel.assets as List<GithubReleaseAsset>?).orEmpty(),
                        )
                    }
                Result.success(normalized)
            } else {
                Log.w(tag, "GitHub releases HTTP $code from $APP_RELEASES_URL")
                Result.failure(Error(context.getString(R.string.network_error)))
            }
        } catch (e: Exception) {
            Log.e(tag, e.toString())
            Result.failure(Error(context.getString(R.string.network_error)))
        } finally {
            conn?.disconnect()
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun tryGetNewVersion() : Result<GithubRelease> {
        try {
            val skippedVersions = sharedPreferences.getString("skip_updates", "")
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?: emptySet()

            val releasesResult = fetchGithubReleasesResult()
            val res = releasesResult.getOrElse { err ->
                return Result.failure(err)
            }

            sharedPreferences.edit().putLong(APP_LAST_CHECK_KEY, System.currentTimeMillis()).apply()

            if (res.isEmpty()) {
                return Result.failure(Error(context.getString(R.string.you_are_in_latest_version)))
            }

            val currentVersion = BuildConfig.VERSION_NAME
            val currentParsed = parseVersion(currentVersion)
                ?: return Result.failure(Error(context.getString(R.string.you_are_in_latest_version)))

            val useBeta = sharedPreferences.getBoolean("update_beta", false)

            // Prefer releases that carry at least one downloadable APK asset; ignore non-semver tags like nightly-*
            val versioned = res.mapNotNull { release ->
                val parsed = parseVersion(release.tag_name, prereleaseHint = release.prerelease) ?: return@mapNotNull null
                release to parsed
            }
            val candidates = versioned.filter { (rel, _) ->
                rel.assets.any { it.name.endsWith(".apk", ignoreCase = true) }
            }.ifEmpty { versioned }

            if (candidates.isEmpty()) {
                return Result.failure(Error(context.getString(R.string.you_are_in_latest_version)))
            }

            val latestStable = candidates
                .filterNot { (_, parsed) -> parsed.isPrerelease }
                .maxByOrNull { (_, parsed) -> parsed }

            val chosen: Pair<GithubRelease, ParsedVersion> = if (useBeta) {
                val latestAny = candidates.maxByOrNull { (_, parsed) -> parsed }
                // If latest stable is strictly higher than current and >= latest beta, prefer stable
                if (latestStable != null && (latestAny == null || latestStable.second >= latestAny.second)) {
                    latestStable
                } else {
                    latestAny ?: return Result.failure(Error(context.getString(R.string.you_are_in_latest_version)))
                }
            } else {
                latestStable ?: return Result.failure(Error(context.getString(R.string.you_are_in_latest_version)))
            }

            val (v, incomingParsed) = chosen

            val isInLatest = if (!useBeta && currentParsed.isPrerelease) {
                // Allow downgrading/switching from beta back to stable
                false
            } else {
                currentParsed >= incomingParsed
            }

            if (isInLatest || skippedVersions.contains(v.tag_name)) {
                return Result.failure(Error(context.getString(R.string.you_are_in_latest_version)))
            }
            return Result.success(v)
        } catch (e: Exception) {
            e.printStackTrace()
            return Result.failure(e)
        }
    }

    fun getGithubReleases(): List<GithubRelease> {
        return fetchGithubReleasesResult().getOrDefault(emptyList())
    }

    data class YTDLPUpdateResponse (
        val status: YTDLPUpdateStatus,
        val message: String = ""
    )

    enum class YTDLPUpdateStatus {
        DONE, ALREADY_UP_TO_DATE, PROCESSING, ERROR
    }

    suspend fun updateYTDL(c: String? = null) : YTDLPUpdateResponse =
        withContext(Dispatchers.IO){
            val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
            if (updatingYTDL) {
                return@withContext YTDLPUpdateResponse(YTDLPUpdateStatus.PROCESSING)
            }

            updatingYTDL = true

            try {
                val channel = if (c.isNullOrBlank()) sharedPreferences.getString("ytdlp_source", "stable") else c

                val response = when(channel) {
                    "stable", "nightly", "master" -> {
                        val res = RuntimeManager.getInstance().updateYTDL(context, channelMap[channel]!!)
                        if (res != RuntimeManager.UpdateStatus.DONE) {
                            YTDLPUpdateResponse(YTDLPUpdateStatus.ALREADY_UP_TO_DATE)
                        }else {
                            val version = RuntimeManager.getInstance().version(context)
                            YTDLPUpdateResponse(YTDLPUpdateStatus.DONE, "Updated yt-dlp to ${channel}@${version}")
                        }
                    }
                    else -> {
                        val request = YTDLRequest(emptyList())
                        request.addOption("--update-to", "$channel")

                        val res = RuntimeManager.getInstance().execute(request)
                        val out = res.out.lines().last { it.isNotBlank() }

                        when {
                            out.contains("ERROR") -> YTDLPUpdateResponse(YTDLPUpdateStatus.ERROR, out)
                            out.contains("yt-dlp is up to date") -> YTDLPUpdateResponse(YTDLPUpdateStatus.ALREADY_UP_TO_DATE, out)
                            else -> YTDLPUpdateResponse(YTDLPUpdateStatus.DONE, out)
                        }
                    }
                }

                if (response.status == YTDLPUpdateStatus.DONE || response.status == YTDLPUpdateStatus.ALREADY_UP_TO_DATE) {
                    sharedPreferences.edit().putLong(YTDLP_LAST_CHECK_KEY, System.currentTimeMillis()).apply()
                }
                response
            } finally {
                updatingYTDL = false
            }
        }

    private fun selectBestApkAsset(assets: List<GithubReleaseAsset>): GithubReleaseAsset? {
        val apkAssets = assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) && it.browser_download_url.isNotBlank()
        }
        if (apkAssets.isEmpty()) return null

        // Filter out incompatible flavors (foss / izzy) for github updates
        val flavorFiltered = apkAssets.filter { asset ->
            val lower = asset.name.lowercase()
            !lower.contains("foss") && !lower.contains("izzy")
        }.ifEmpty { apkAssets }

        // Match debug vs release APKs when available, falling back cleanly if only one build type is published
        val buildTypePreferred = if (BuildConfig.DEBUG) {
            val debugMatches = flavorFiltered.filter { it.name.contains("debug", ignoreCase = true) }
            val releaseMatches = flavorFiltered.filterNot { it.name.contains("debug", ignoreCase = true) }
            debugMatches.ifEmpty { releaseMatches }.ifEmpty { flavorFiltered }
        } else {
            flavorFiltered.filterNot { it.name.contains("debug", ignoreCase = true) }.ifEmpty { flavorFiltered }
        }

        // 1. Exact ABI match in device preference order (e.g. arm64-v8a first)
        for (abi in Build.SUPPORTED_ABIS) {
            val abiMatch = buildTypePreferred.firstOrNull { it.name.contains(abi, ignoreCase = true) }
            if (abiMatch != null) return abiMatch
        }

        // 2. Universal APK (matches YTDLnis-Extended-<ver>-universal-release-github.apk)
        buildTypePreferred.firstOrNull { it.name.contains("universal", ignoreCase = true) }?.let { return it }

        // 3. Any remaining compatible APK (e.g. single custom-named APK attached to release)
        return buildTypePreferred.firstOrNull() ?: apkAssets.firstOrNull()
    }

    @SuppressLint("Range", "UnspecifiedRegisterReceiverFlag")
    suspend fun downloadReleaseApk(release: GithubRelease, onProgress: (Long) -> Unit) : Result<File> {
        return withContext(Dispatchers.IO) {
            var tempApk: File? = null
            try {
                val releaseVersion = selectBestApkAsset(release.assets)
                    ?: return@withContext Result.failure(Exception(context.getString(R.string.couldnt_find_apk)))

                File(FileUtil.getDefaultApksPath()).mkdirs()
                val fileName = releaseVersion.name.ifBlank {
                    releaseVersion.browser_download_url.substringAfterLast('/').ifBlank { "update.apk" }
                }
                val targetApk = File(FileUtil.getDefaultApksPath(), fileName)
                tempApk = targetApk

                val request = Request.Builder()
                    .url(releaseVersion.browser_download_url)
                    .header("User-Agent", APP_USER_AGENT)
                    .build()

                sharedClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val errBody = runCatching { response.body.string() }.getOrDefault("HTTP ${response.code}")
                        return@withContext Result.failure(Throwable(errBody.ifBlank { "HTTP ${response.code}" }))
                    }

                    val body = response.body
                    val totalBytes = body.contentLength().takeIf { it > 0L } ?: releaseVersion.size
                    var bytesDownloaded = 0L

                    body.byteStream().use { inputStream ->
                        targetApk.outputStream().use { outputStream ->
                            val buffer = ByteArray(8192) // 8KB buffer
                            var bytesRead: Int

                            while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                                if (!isActive) throw CancellationException("Download cancelled by user")

                                outputStream.write(buffer, 0, bytesRead)
                                bytesDownloaded += bytesRead

                                if (totalBytes > 0L) {
                                    val progress = ((bytesDownloaded * 100L) / totalBytes).coerceIn(0L, 100L)
                                    onProgress(progress)
                                }
                            }
                        }
                    }
                }

                onProgress(100L)
                Result.success(targetApk)
            } catch (e: CancellationException) {
                runCatching { tempApk?.delete() }
                throw e
            } catch (e: Exception) {
                runCatching { tempApk?.delete() }
                Result.failure(e)
            }
        }
    }

    companion object {
        const val APP_GITHUB_REPO = "sunilshahid/ytdlnis"
        const val APP_REPO_URL = "https://github.com/$APP_GITHUB_REPO"
        const val APP_RELEASES_PAGE_URL = "$APP_REPO_URL/releases"
        const val APP_RELEASES_URL = "https://api.github.com/repos/$APP_GITHUB_REPO/releases"
        val APP_USER_AGENT = "YTDLnis-Extended/${BuildConfig.VERSION_NAME} ($APP_REPO_URL)"
        private val SEMVER_REGEX = Regex("""^(\d+(?:\.\d+)*)""")

        const val APP_LAST_CHECK_KEY = "app_last_update_check"
        const val YTDLP_LAST_CHECK_KEY = "ytdlp_last_update_check"
        var updatingYTDL = false
        var updatingApp = false
    }
}