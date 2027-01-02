package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.idm.engine.VortexCheckpointStore
import com.deniscerri.ytdl.idm.engine.VortexLinkExpiredException
import com.deniscerri.ytdl.idm.engine.VortexSegmentedDownloader
import com.deniscerri.ytdl.idm.network.VortexHeaderSanitizer
import com.deniscerri.ytdl.idm.network.VortexHttpClientFactory
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class VortexSegmentedDownloaderTest {

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun randomPayload(size: Int, seed: Long): ByteArray =
        ByteArray(size).also { Random(seed).nextBytes(it) }

    private fun startServer(configure: (HttpServer) -> Unit): Pair<HttpServer, String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        configure(server)
        server.start()
        return server to "http://127.0.0.1:${server.address.port}"
    }

    @Test
    fun downloadToFile_eightWorkersWorkStealingMatchesSha256() = runBlocking {
        val payload = randomPayload(3 * 1024 * 1024 + 137, 42L)
        val rangeCalls = AtomicInteger(0)
        val (server, baseUrl) = startServer { srv ->
            srv.createContext("/video.mp4") { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val callNum = rangeCalls.incrementAndGet()
                    val spec = range.removePrefix("bytes=")
                    val start = spec.substringBefore('-').toLong()
                    val endRaw = spec.substringAfter('-', "")
                    val end = if (endRaw.isEmpty()) payload.size - 1L else endRaw.toLong().coerceAtMost(payload.size - 1L)
                    val len = (end - start + 1L).toInt()
                    ex.responseHeaders.add("ETag", "\"v1\"")
                    ex.responseHeaders.add("Accept-Ranges", "bytes")
                    ex.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
                    ex.sendResponseHeaders(206, len.toLong())
                    ex.responseBody.use { out ->
                        // Artificially slow down Worker #1 (start == 0) slightly to trigger peer work-stealing
                        if (callNum == 1) {
                            var off = start.toInt()
                            val endInt = end.toInt()
                            while (off <= endInt) {
                                val step = minOf(16 * 1024, endInt - off + 1)
                                out.write(payload, off, step)
                                off += step
                                Thread.sleep(2L)
                            }
                        } else {
                            out.write(payload, start.toInt(), len)
                        }
                    }
                } else {
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
            }
        }
        val tmpDir = Files.createTempDirectory("vortex_seg_8w").toFile()
        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            assertNull("Vortex client must never enable HTTP disk cache", client.cache)
            val partFile = File(tmpDir, "video.part")
            val res = VortexSegmentedDownloader.downloadToFile(
                baseClient = client,
                config = VortexSegmentedDownloader.RequestConfig(
                    url = "$baseUrl/video.mp4",
                    maxConnections = 8,
                ),
                tempDir = tmpDir,
                partFile = partFile,
            )
            assertEquals(payload.size.toLong(), res.totalBytes)
            assertTrue("Expected multi-connection range requests", rangeCalls.get() >= 4)
            assertArrayEquals(sha256(payload), sha256(partFile.readBytes()))
        } finally {
            server.stop(0)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun downloadToFile_fallsBackOn200And416() = runBlocking {
        val payload = randomPayload(300 * 1024, 99L)
        val (server, baseUrl) = startServer { srv ->
            srv.createContext("/no-range.mp4") { ex ->
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            srv.createContext("/reject-range.mp4") { ex ->
                if (ex.requestHeaders.getFirst("Range") != null) {
                    ex.sendResponseHeaders(416, -1)
                    ex.close()
                } else {
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
            }
        }
        val tmpDir = Files.createTempDirectory("vortex_fallback").toFile()
        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val f1 = File(tmpDir, "f1.part")
            VortexSegmentedDownloader.downloadToFile(
                baseClient = client,
                config = VortexSegmentedDownloader.RequestConfig(url = "$baseUrl/no-range.mp4", maxConnections = 4),
                tempDir = File(tmpDir, "d1"),
                partFile = f1,
            )
            assertArrayEquals(sha256(payload), sha256(f1.readBytes()))

            val f2 = File(tmpDir, "f2.part")
            VortexSegmentedDownloader.downloadToFile(
                baseClient = client,
                config = VortexSegmentedDownloader.RequestConfig(url = "$baseUrl/reject-range.mp4", maxConnections = 4),
                tempDir = File(tmpDir, "d2"),
                partFile = f2,
            )
            assertArrayEquals(sha256(payload), sha256(f2.readBytes()))
        } finally {
            server.stop(0)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun downloadToFile_pauseResumeAndIfRangeMismatchRestart() = runBlocking {
        val payloadV1 = randomPayload(2 * 1024 * 1024 + 55, 7L)
        val payloadV2 = randomPayload(2 * 1024 * 1024 + 55, 8L)
        val activeVersion = AtomicInteger(1)
        val (server, baseUrl) = startServer { srv ->
            srv.createContext("/resumable.mp4") { ex ->
                val ver = activeVersion.get()
                val data = if (ver == 1) payloadV1 else payloadV2
                val etag = "\"ver-$ver\""
                val ifRange = ex.requestHeaders.getFirst("If-Range")
                val range = ex.requestHeaders.getFirst("Range")
                if (ifRange != null && ifRange != etag) {
                    ex.responseHeaders.add("ETag", etag)
                    ex.sendResponseHeaders(200, data.size.toLong())
                    ex.responseBody.use { it.write(data) }
                    return@createContext
                }
                if (range != null && range.startsWith("bytes=")) {
                    val spec = range.removePrefix("bytes=")
                    val start = spec.substringBefore('-').toLong()
                    val endRaw = spec.substringAfter('-', "")
                    val end = if (endRaw.isEmpty()) data.size - 1L else endRaw.toLong().coerceAtMost(data.size - 1L)
                    val len = (end - start + 1L).toInt()
                    ex.responseHeaders.add("ETag", etag)
                    ex.responseHeaders.add("Content-Range", "bytes $start-$end/${data.size}")
                    ex.sendResponseHeaders(206, len.toLong())
                    ex.responseBody.use { out ->
                        var off = start.toInt()
                        val endInt = end.toInt()
                        while (off <= endInt) {
                            val step = minOf(32 * 1024, endInt - off + 1)
                            out.write(data, off, step)
                            off += step
                            Thread.sleep(1L)
                        }
                    }
                } else {
                    ex.responseHeaders.add("ETag", etag)
                    ex.sendResponseHeaders(200, data.size.toLong())
                    ex.responseBody.use { it.write(data) }
                }
            }
        }
        val tmpDir = Files.createTempDirectory("vortex_resume").toFile()
        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val partFile = File(tmpDir, "media.part")
            val cancelFlag = AtomicBoolean(false)

            // Phase A: Cancel mid-way and confirm checkpoint saved
            try {
                VortexSegmentedDownloader.downloadToFile(
                    baseClient = client,
                    config = VortexSegmentedDownloader.RequestConfig(
                        url = "$baseUrl/resumable.mp4",
                        maxConnections = 4,
                        isCancelled = { cancelFlag.get() },
                        onProgress = { snap ->
                            if (snap.downloadedBytes >= 300 * 1024L) {
                                cancelFlag.set(true)
                            }
                        },
                    ),
                    tempDir = tmpDir,
                    partFile = partFile,
                )
            } catch (_: Throwable) {
                // Expected cancellation
            }
            val cp = VortexCheckpointStore.load(tmpDir)
            assertNotNull("Checkpoint must exist after mid-download pause", cp)

            // Phase B: Switch server ETag -> If-Range mismatch triggers clean byte-0 restart to payloadV2!
            activeVersion.set(2)
            VortexSegmentedDownloader.downloadToFile(
                baseClient = client,
                config = VortexSegmentedDownloader.RequestConfig(
                    url = "$baseUrl/resumable.mp4",
                    maxConnections = 4,
                ),
                tempDir = tmpDir,
                partFile = partFile,
            )
            assertArrayEquals(sha256(payloadV2), sha256(partFile.readBytes()))
        } finally {
            server.stop(0)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun downloadToFile_handles429StepDownAnd403LinkExpired() = runBlocking {
        val payload = randomPayload(1500 * 1024, 123L)
        val hits = AtomicInteger(0)
        val (server, baseUrl) = startServer { srv ->
            srv.createContext("/throttled.mp4") { ex ->
                if (hits.incrementAndGet() == 2) {
                    ex.sendResponseHeaders(429, -1)
                    ex.close()
                    return@createContext
                }
                val range = ex.requestHeaders.getFirst("Range").orEmpty().removePrefix("bytes=")
                val start = range.substringBefore('-').toLongOrNull() ?: 0L
                val endRaw = range.substringAfter('-', "")
                val end = if (endRaw.isEmpty()) payload.size - 1L else endRaw.toLong().coerceAtMost(payload.size - 1L)
                val len = (end - start + 1L).toInt()
                ex.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
                ex.sendResponseHeaders(206, len.toLong())
                ex.responseBody.use { it.write(payload, start.toInt(), len) }
            }
            srv.createContext("/expired.mp4") { ex ->
                ex.sendResponseHeaders(403, -1)
                ex.close()
            }
        }
        val tmpDir = Files.createTempDirectory("vortex_429").toFile()
        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val f = File(tmpDir, "ok.part")
            VortexSegmentedDownloader.downloadToFile(
                baseClient = client,
                config = VortexSegmentedDownloader.RequestConfig(url = "$baseUrl/throttled.mp4", maxConnections = 4),
                tempDir = tmpDir,
                partFile = f,
            )
            assertArrayEquals(sha256(payload), sha256(f.readBytes()))

            try {
                VortexSegmentedDownloader.downloadToFile(
                    baseClient = client,
                    config = VortexSegmentedDownloader.RequestConfig(url = "$baseUrl/expired.mp4", maxConnections = 2),
                    tempDir = File(tmpDir, "exp"),
                    partFile = File(tmpDir, "exp.part"),
                )
                fail("Expected VortexLinkExpiredException on HTTP 403")
            } catch (e: VortexLinkExpiredException) {
                assertEquals(403, e.httpCode)
            }
        } finally {
            server.stop(0)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun streamToVault_multiWorkerRamWindowMatchesSha256WithZeroDisk() = runBlocking {
        val payload = randomPayload(2 * 1024 * 1024 + 999, 555L)
        val (server, baseUrl) = startServer { srv ->
            srv.createContext("/vault.mp4") { ex ->
                val range = ex.requestHeaders.getFirst("Range").orEmpty().removePrefix("bytes=")
                val start = range.substringBefore('-').toLongOrNull() ?: 0L
                val endRaw = range.substringAfter('-', "")
                val end = if (endRaw.isEmpty()) payload.size - 1L else endRaw.toLong().coerceAtMost(payload.size - 1L)
                val len = (end - start + 1L).toInt()
                ex.responseHeaders.add("ETag", "\"vault-e1\"")
                ex.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
                ex.sendResponseHeaders(206, len.toLong())
                ex.responseBody.use { it.write(payload, start.toInt(), len) }
            }
        }
        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val out = ByteArrayOutputStream(payload.size)
            val written = VortexSegmentedDownloader.streamToVault(
                baseClient = client,
                config = VortexSegmentedDownloader.RequestConfig(url = "$baseUrl/vault.mp4", maxConnections = 4),
                maxRamBytes = 1024 * 1024, // Tight 1 MiB RAM sliding window
                output = out,
            )
            assertEquals(payload.size.toLong(), written)
            assertArrayEquals(sha256(payload), sha256(out.toByteArray()))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun headerSanitizer_stripsCookiesAndAuthOnCrossHostRedirect() {
        var receivedCookie: String? = "NOT_HIT"
        var receivedAuth: String? = "NOT_HIT"
        val (targetServer, targetBase) = startServer { srv ->
            srv.createContext("/final") { ex ->
                receivedCookie = ex.requestHeaders.getFirst("Cookie")
                receivedAuth = ex.requestHeaders.getFirst("Authorization")
                val body = "ok".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        val (originServer, originBase) = startServer { srv ->
            srv.createContext("/redir") { ex ->
                // Redirect to `localhost` (different host string than `127.0.0.1`)
                val loc = targetBase.replace("127.0.0.1", "localhost") + "/final"
                ex.responseHeaders.add("Location", loc)
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
        }
        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val req = Request.Builder()
                .url("$originBase/redir")
                .header("Cookie", "session=secret123")
                .header("Authorization", "Bearer topsecret")
                .build()
            VortexHeaderSanitizer.executeWithSafeRedirects(client, req).use { resp ->
                assertEquals(200, resp.code)
            }
            assertNull("Cookie MUST be stripped on cross-host redirect", receivedCookie)
            assertNull("Authorization MUST be stripped on cross-host redirect", receivedAuth)
        } finally {
            originServer.stop(0)
            targetServer.stop(0)
        }
    }
}
