package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.idm.engine.VortexAdaptiveDownloader
import com.deniscerri.ytdl.idm.engine.VortexRemuxer
import com.deniscerri.ytdl.idm.network.VortexHttpClientFactory
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class VortexAdaptiveDownloaderTest {

    private fun startServer(configure: (HttpServer) -> Unit): Pair<HttpServer, String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        configure(server)
        server.start()
        return server to "http://127.0.0.1:${server.address.port}"
    }

    @Test
    fun streamTrackToSink_decryptsAes128HlsSegmentsInStrictOrderWithZeroDisk() = runBlocking {
        val key = ByteArray(16) { (0x10 + it).toByte() }
        val plainSegs = (0 until 6).map { i -> "SEGMENT_${i}_".repeat(4000).toByteArray() }
        val encSegs = plainSegs.mapIndexed { idx, plain ->
            val iv = ByteArray(16)
            ByteBuffer.wrap(iv, 8, 8).putLong(100L + idx)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(plain)
        }
        val m3u8 = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            appendLine("#EXT-X-TARGETDURATION:6")
            appendLine("#EXT-X-MEDIA-SEQUENCE:100")
            appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"")
            for (i in plainSegs.indices) {
                appendLine("#EXTINF:6.0,")
                appendLine("seg_$i.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }

        val (server, baseUrl) = startServer { srv ->
            srv.createContext("/index.m3u8") { ex ->
                val b = m3u8.toByteArray()
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            }
            srv.createContext("/key.bin") { ex ->
                ex.sendResponseHeaders(200, key.size.toLong())
                ex.responseBody.use { it.write(key) }
            }
            for (i in encSegs.indices) {
                srv.createContext("/seg_$i.ts") { ex ->
                    val b = encSegs[i]
                    ex.sendResponseHeaders(200, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
            }
        }

        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val spec = VortexJobSpec(
                url = "$baseUrl/index.m3u8",
                kind = IdmMediaKind.HLS,
                title = "AES Test",
                filename = "aes_test.mp4",
                connections = 4,
            )
            val plan = VortexAdaptiveDownloader.resolvePlan(client, spec, { false }, { false })
            val track = plan.videoTrack!!
            assertEquals(6, track.segments.size)
            assertTrue(track.isMpegTsHls)

            val collected = ByteArrayOutputStream()
            val keyCache = ConcurrentHashMap<String, ByteArray>()
            VortexAdaptiveDownloader.streamTrackToSink(
                client = client,
                track = track,
                headers = emptyMap(),
                cookieHeader = "",
                netscapeCookies = "",
                workers = 4,
                ramCapBytes = 128 * 1024, // Tight sliding window
                keyCache = keyCache,
                isCancelled = { false },
                isVpnBlocked = { false },
                writeChunk = { bytes -> collected.write(bytes) },
            )
            val expected = ByteArrayOutputStream().apply { plainSegs.forEach { write(it) } }.toByteArray()
            assertArrayEquals(expected, collected.toByteArray())
            keyCache.values.forEach { it.fill(0) }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun streamTrackToSink_emitsFmp4InitMapBeforeSegmentsAndResolvesDualDash() = runBlocking {
        val initBytes = "FTYP_MOOV_INIT_HEADER".toByteArray()
        val seg0 = "MOOF_MDAT_SEG_0".toByteArray()
        val seg1 = "MOOF_MDAT_SEG_1".toByteArray()
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <SegmentTemplate timescale="1" duration="4" startNumber="0" initialization="init.mp4" media="v_${'$'}Number${'$'}.m4s"/>
                  <Representation id="v720" width="1280" height="720" bandwidth="2000000" codecs="avc1.4d401f"/>
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4" lang="en">
                  <SegmentTemplate timescale="1" duration="4" startNumber="0" initialization="init.mp4" media="v_${'$'}Number${'$'}.m4s"/>
                  <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val (server, baseUrl) = startServer { srv ->
            srv.createContext("/manifest.mpd") { ex ->
                val b = mpd.toByteArray()
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            }
            srv.createContext("/init.mp4") { ex ->
                ex.sendResponseHeaders(200, initBytes.size.toLong())
                ex.responseBody.use { it.write(initBytes) }
            }
            srv.createContext("/v_0.m4s") { ex ->
                ex.sendResponseHeaders(200, seg0.size.toLong())
                ex.responseBody.use { it.write(seg0) }
            }
            srv.createContext("/v_1.m4s") { ex ->
                ex.sendResponseHeaders(200, seg1.size.toLong())
                ex.responseBody.use { it.write(seg1) }
            }
        }

        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val spec = VortexJobSpec(
                url = "$baseUrl/manifest.mpd",
                kind = IdmMediaKind.DASH,
                title = "DASH Test",
                filename = "dash.mp4",
                dashVideoRepId = "v720",
                dashAudioRepId = "a128",
            )
            val plan = VortexAdaptiveDownloader.resolvePlan(client, spec, { false }, { false })
            val videoTrack = plan.videoTrack!!
            assertNotNull(plan.audioTrack)
            assertTrue(videoTrack.isFmp4)

            val out = ByteArrayOutputStream()
            VortexAdaptiveDownloader.streamTrackToSink(
                client = client,
                track = videoTrack,
                headers = emptyMap(),
                cookieHeader = "",
                netscapeCookies = "",
                workers = 2,
                ramCapBytes = 64 * 1024,
                keyCache = ConcurrentHashMap(),
                isCancelled = { false },
                isVpnBlocked = { false },
                writeChunk = { out.write(it) },
            )
            val expected = initBytes + seg0 + seg1
            assertArrayEquals(expected, out.toByteArray())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun resolvePlan_autoPromotesAudioOnlyHlsPlaylistAndBuildsOptionalVideoMapArgs() {
        val audioHls = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            seg_0.mp3?token=abc
            #EXTINF:8.5,
            seg_1.mp3?token=abc
            #EXT-X-ENDLIST
        """.trimIndent()
        val (server, baseUrl) = startServer { srv ->
            srv.createContext("/audio.m3u8") { ex ->
                val b = audioHls.toByteArray()
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            }
        }
        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val spec = VortexJobSpec(
                url = "$baseUrl/audio.m3u8",
                kind = IdmMediaKind.HLS,
                title = "SoundCloud Track",
                filename = "track.mp4",
                audioOnly = false,
            )
            val plan = VortexAdaptiveDownloader.resolvePlan(client, spec, { false }, { false })
            assertNull(plan.videoTrack)
            val audioTrack = plan.audioTrack
            assertNotNull(audioTrack)
            assertEquals("MP3", audioTrack?.codecHint)
            assertFalse(audioTrack?.isMpegTsHls == true)
            assertEquals(2, audioTrack?.segments?.size)

            val singleInputArgs = VortexRemuxer.buildFfmpegArgs(
                ffmpegExe = "ffmpeg",
                videoInput = "in.ts",
                audioInput = null,
                outputTarget = "out.mp4",
                outputExt = "mp4",
                isMpegTsHls = true,
                audioCodecHint = "",
                audioOnly = false,
                isVaultPipeOutput = false,
            )
            assertTrue("Expected optional video map 0:V:0?", "0:V:0?" in singleInputArgs)

            val vaultAudioArgs = VortexRemuxer.buildFfmpegArgs(
                ffmpegExe = "ffmpeg",
                videoInput = "pipe:0",
                audioInput = null,
                outputTarget = "pipe:1",
                outputExt = "m4a",
                isMpegTsHls = false,
                audioCodecHint = "AAC",
                audioOnly = true,
                isVaultPipeOutput = true,
                videoInputFormat = "mp4",
            )
            assertTrue("-vn" in vaultAudioArgs)
            assertTrue("0:a:0" in vaultAudioArgs)
            assertTrue("mp4" in vaultAudioArgs)
        } finally {
            server.stop(0)
        }
    }
}
