package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.idm.engine.SabrFallbackToYtDlp
import com.deniscerri.ytdl.idm.network.VortexHttpClientFactory
import com.deniscerri.ytdl.idm.youtube.SabrProtoWire
import com.deniscerri.ytdl.idm.youtube.UmpCodec
import com.deniscerri.ytdl.idm.youtube.VortexYoutubeSabrDownloader
import com.deniscerri.ytdl.idm.youtube.YoutubePlayerResponseParser
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class VortexYoutubeSabrTest {

    private fun buildMediaHeaderBytes(
        headerId: Int,
        itag: Int,
        isInit: Boolean,
        seq: Int,
        startMs: Long,
        durMs: Long,
        contentLen: Long,
    ): ByteArray = SabrProtoWire.WireWriter().apply {
        writeVarintFieldAlways(1, headerId.toLong())
        writeVarintFieldAlways(3, itag.toLong())
        if (isInit) writeBoolField(8, true)
        if (seq > 0) writeVarintFieldAlways(9, seq.toLong())
        if (startMs > 0L) writeVarintFieldAlways(11, startMs)
        if (durMs > 0L) writeVarintFieldAlways(12, durMs)
        writeVarintFieldAlways(14, contentLen)
    }.toByteArray()

    private fun buildFormatInitMeta(itag: Int, endTimeMs: Long, endSeg: Int): ByteArray =
        SabrProtoWire.WireWriter().apply {
            writeMessageField(2) { writeVarintFieldAlways(1, itag.toLong()) }
            writeVarintFieldAlways(3, endTimeMs)
            writeVarintFieldAlways(4, endSeg.toLong())
        }.toByteArray()

    private fun buildNextPolicy(cookie: ByteArray): ByteArray =
        SabrProtoWire.WireWriter().apply {
            writeBytesField(7, cookie)
        }.toByteArray()

    private fun mediaPart(headerId: Int, data: ByteArray): ByteArray =
        UmpCodec.encodePart(UmpCodec.PART_MEDIA, byteArrayOf(headerId.toByte()) + data)

    private fun mediaEndPart(headerId: Int): ByteArray =
        UmpCodec.encodePart(UmpCodec.PART_MEDIA_END, byteArrayOf(headerId.toByte()))

    private fun extractField2Itags(reqBody: ByteArray): List<Int> {
        val r = SabrProtoWire.WireReader(reqBody)
        val out = mutableListOf<Int>()
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            if (fn == 2 && wt == 2) {
                out.add(SabrProtoWire.decodeFormatId(r.readBytes()).itag)
            } else {
                r.skipField(wt)
            }
        }
        return out
    }

    @Test
    fun runSabrSession_multiRoundDownloadAndPlaybackCookiePropagation() = runBlocking {
        val vInit = "VIDEO_INIT_BOX".toByteArray()
        val vSeg1 = "VIDEO_SEG_1_PAYLOAD".toByteArray()
        val vSeg2 = "VIDEO_SEG_2_PAYLOAD".toByteArray()
        val aInit = "AUDIO_INIT_BOX".toByteArray()
        val aSeg1 = "AUDIO_SEG_1_PAYLOAD".toByteArray()
        val aSeg2 = "AUDIO_SEG_2_PAYLOAD".toByteArray()
        val serverCookie = "srv_pb_cookie_v1".toByteArray()

        val rounds = AtomicInteger(0)
        var round1InitItags: List<Int> = listOf(-1)
        var round2InitItags: List<Int> = emptyList()
        var round2HadServerCookie = false

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/videoplayback") { ex ->
            val reqBody = ex.requestBody.readBytes()
            val round = rounds.incrementAndGet()
            val initItags = extractField2Itags(reqBody)
            val bodyOut = ByteArrayOutputStream()
            if (round == 1) {
                round1InitItags = initItags
                bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_FORMAT_INITIALIZATION_METADATA, buildFormatInitMeta(137, 10_000L, 2)))
                bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_FORMAT_INITIALIZATION_METADATA, buildFormatInitMeta(140, 10_000L, 2)))
                bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_NEXT_REQUEST_POLICY, buildNextPolicy(serverCookie)))
                // Simulate real YouTube behavior: ONLY send init segments when NOT already listed in Field 2!
                if (137 !in initItags) {
                    // Deliver seg 1 BEFORE init to verify order-safe init buffering too!
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(2, 137, false, 1, 0L, 5000L, vSeg1.size.toLong())))
                    bodyOut.write(mediaPart(2, vSeg1))
                    bodyOut.write(mediaEndPart(2))
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(1, 137, true, 0, 0L, 0L, vInit.size.toLong())))
                    bodyOut.write(mediaPart(1, vInit))
                    bodyOut.write(mediaEndPart(1))
                }
                if (140 !in initItags) {
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(3, 140, true, 0, 0L, 0L, aInit.size.toLong())))
                    bodyOut.write(mediaPart(3, aInit))
                    bodyOut.write(mediaEndPart(3))
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(4, 140, false, 1, 0L, 5000L, aSeg1.size.toLong())))
                    bodyOut.write(mediaPart(4, aSeg1))
                    bodyOut.write(mediaEndPart(4))
                }
            } else {
                round2InitItags = initItags
                // Verify server playbackCookie came back in Round 2 request body
                round2HadServerCookie = String(reqBody).contains("srv_pb_cookie_v1")
                bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(5, 137, false, 2, 5000L, 5000L, vSeg2.size.toLong())))
                bodyOut.write(mediaPart(5, vSeg2))
                bodyOut.write(mediaEndPart(5))
                bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(6, 140, false, 2, 5000L, 5000L, aSeg2.size.toLong())))
                bodyOut.write(mediaPart(6, aSeg2))
                bodyOut.write(mediaEndPart(6))
            }
            val respBytes = bodyOut.toByteArray()
            ex.sendResponseHeaders(200, respBytes.size.toLong())
            ex.responseBody.use { it.write(respBytes) }
        }
        server.start()

        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val b64 = Base64.getEncoder()
            val spec = VortexJobSpec(
                url = "http://127.0.0.1:${server.address.port}/videoplayback",
                kind = IdmMediaKind.YOUTUBE_SABR,
                title = "SABR Test",
                filename = "sabr.mp4",
                sabrContext = VortexSabrJobContext(
                    videoId = "dQw4w9WgXcQ",
                    streamingUrl = "http://127.0.0.1:${server.address.port}/videoplayback?rn=99&id=test",
                    ustreamerConfigB64 = b64.encodeToString("cfg".toByteArray()),
                    clientInfoB64 = b64.encodeToString("cli".toByteArray()),
                    poTokenB64 = b64.encodeToString("pot".toByteArray()),
                    selectedVideoFormat = VortexSabrFormatSpec(itag = 137),
                    selectedAudioFormat = VortexSabrFormatSpec(itag = 140),
                    durationMs = 10_000L,
                ),
            )
            val gotVideo = ByteArrayOutputStream()
            val gotAudio = ByteArrayOutputStream()
            VortexYoutubeSabrDownloader.runSabrSession(
                client = client,
                spec = spec,
                isCancelled = { false },
                isVpnBlocked = { false },
                onProgress = {},
                onVideoChunk = { gotVideo.write(it) },
                onAudioChunk = { gotAudio.write(it) },
                allowLoopbackForTest = true,
            )

            assertEquals(2, rounds.get())
            assertTrue("Round 1 must NOT send initialization_format_ids (Field 2), got: $round1InitItags", round1InitItags.isEmpty())
            assertEquals(setOf(137, 140), round2InitItags.toSet())
            assertTrue("Round 2 must send back server playbackCookie", round2HadServerCookie)
            assertArrayEquals(vInit + vSeg1 + vSeg2, gotVideo.toByteArray())
            assertArrayEquals(aInit + aSeg1 + aSeg2, gotAudio.toByteArray())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun runSabrSession_recoversFromMidStreamSocketAbortAndCompletes() = runBlocking {
        val vInit = "WEBM_INIT_HDR".toByteArray()
        val vSeg1 = "WEBM_CLUSTER_1".toByteArray()
        val vSeg2 = "WEBM_CLUSTER_2".toByteArray()
        val aInit = "OPUS_INIT_HDR".toByteArray()
        val aSeg1 = "OPUS_CLUSTER_1".toByteArray()
        val aSeg2 = "OPUS_CLUSTER_2".toByteArray()

        val rounds = AtomicInteger(0)
        val retryMessages = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/videoplayback") { ex ->
            ex.requestBody.readBytes()
            val round = rounds.incrementAndGet()
            val bodyOut = ByteArrayOutputStream()
            when (round) {
                1 -> {
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_FORMAT_INITIALIZATION_METADATA, buildFormatInitMeta(248, 10_000L, 2)))
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_FORMAT_INITIALIZATION_METADATA, buildFormatInitMeta(251, 10_000L, 2)))
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(1, 248, true, 0, 0L, 0L, vInit.size.toLong())))
                    bodyOut.write(mediaPart(1, vInit))
                    bodyOut.write(mediaEndPart(1))
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(2, 248, false, 1, 0L, 5000L, vSeg1.size.toLong())))
                    bodyOut.write(mediaPart(2, vSeg1))
                    bodyOut.write(mediaEndPart(2))
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(3, 251, true, 0, 0L, 0L, aInit.size.toLong())))
                    bodyOut.write(mediaPart(3, aInit))
                    bodyOut.write(mediaEndPart(3))
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(4, 251, false, 1, 0L, 5000L, aSeg1.size.toLong())))
                    bodyOut.write(mediaPart(4, aSeg1))
                    bodyOut.write(mediaEndPart(4))
                    val resp = bodyOut.toByteArray()
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                2 -> {
                    // Simulate mid-transfer TLS/TCP connection abort (truncated UMP payload!)
                    val partialHeader = UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(5, 248, false, 2, 5000L, 5000L, vSeg2.size.toLong()))
                    val truncatedPart = byteArrayOf(UmpCodec.PART_MEDIA.toByte(), 50, 5, 1, 2, 3) // declares 50 bytes, cuts off at 4 -> EOFException!
                    val payload = partialHeader + truncatedPart
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
                else -> {
                    // Retry round delivers clean Segment 2 for both tracks
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(6, 248, false, 2, 5000L, 5000L, vSeg2.size.toLong())))
                    bodyOut.write(mediaPart(6, vSeg2))
                    bodyOut.write(mediaEndPart(6))
                    bodyOut.write(UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, buildMediaHeaderBytes(7, 251, false, 2, 5000L, 5000L, aSeg2.size.toLong())))
                    bodyOut.write(mediaPart(7, aSeg2))
                    bodyOut.write(mediaEndPart(7))
                    val resp = bodyOut.toByteArray()
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
            }
        }
        server.start()

        try {
            val client = VortexHttpClientFactory.createBaseClient(VortexHttpClientFactory.NetworkPrefs())
            val b64 = Base64.getEncoder()
            val spec = VortexJobSpec(
                url = "http://127.0.0.1:${server.address.port}/videoplayback",
                kind = IdmMediaKind.YOUTUBE_SABR,
                title = "SABR Retry Test",
                filename = "sabr.mkv",
                videoCodecHint = "VP9",
                audioCodecHint = "OPUS",
                sabrContext = VortexSabrJobContext(
                    videoId = "dQw4w9WgXcQ",
                    streamingUrl = "http://127.0.0.1:${server.address.port}/videoplayback",
                    ustreamerConfigB64 = b64.encodeToString("cfg".toByteArray()),
                    clientInfoB64 = b64.encodeToString("cli".toByteArray()),
                    poTokenB64 = b64.encodeToString("pot".toByteArray()),
                    selectedVideoFormat = VortexSabrFormatSpec(itag = 248, height = 2160, mimeType = "video/webm; codecs=\"vp9\""),
                    selectedAudioFormat = VortexSabrFormatSpec(itag = 251, mimeType = "audio/webm; codecs=\"opus\""),
                    durationMs = 10_000L,
                ),
            )
            val gotVideo = ByteArrayOutputStream()
            val gotAudio = ByteArrayOutputStream()
            VortexYoutubeSabrDownloader.runSabrSession(
                client = client,
                spec = spec,
                isCancelled = { false },
                isVpnBlocked = { false },
                onProgress = { snap -> if (snap.statusText.contains("retrying")) retryMessages.add(snap.statusText) },
                onVideoChunk = { gotVideo.write(it) },
                onAudioChunk = { gotAudio.write(it) },
                allowLoopbackForTest = true,
            )

            assertEquals(3, rounds.get())
            assertTrue("Expected retry status message", retryMessages.isNotEmpty())
            assertArrayEquals(vInit + vSeg1 + vSeg2, gotVideo.toByteArray())
            assertArrayEquals(aInit + aSeg1 + aSeg2, gotAudio.toByteArray())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun ssrfGuardAndProtectionFallbackWorkStrictly() {
        assertTrue(VortexYoutubeSabrDownloader.isAllowedSabrUrl("https://rr3---sn-abc.googlevideo.com/videoplayback".toHttpUrl()))
        assertFalse(VortexYoutubeSabrDownloader.isAllowedSabrUrl("http://rr3---sn-abc.googlevideo.com/videoplayback".toHttpUrl()))
        assertFalse(VortexYoutubeSabrDownloader.isAllowedSabrUrl("https://evil.example.com/videoplayback".toHttpUrl()))
        assertFalse(VortexYoutubeSabrDownloader.isAllowedSabrUrl("https://googlevideo.com.evil.com/videoplayback".toHttpUrl()))
    }

    @Test
    fun vaultDualQueueCoordinator_handlesBurstWithoutDeadlockAndEnforcesSkewGuard() = runBlocking {
        // 1. >128 KiB single-track video burst before audio arrives finishes cleanly with zero deadlock
        val coord = VortexYoutubeSabrDownloader.VaultDualQueueCoordinator(maxQueuedBytes = 1024 * 1024L)
        val receivedVideo = AtomicInteger(0)
        val receivedAudio = AtomicInteger(0)

        val vDrainer = async(Dispatchers.IO) {
            coord.drainVideoLoop({ false }) { chunk -> receivedVideo.addAndGet(chunk.size) }
        }
        val aDrainer = async(Dispatchers.IO) {
            coord.drainAudioLoop({ false }) { chunk -> receivedAudio.addAndGet(chunk.size) }
        }

        repeat(4) { coord.enqueueVideo(ByteArray(64 * 1024) { 1 }) } // 256 KiB burst (>128 KiB OS pipe)
        coord.enqueueAudio(ByteArray(32 * 1024) { 2 })
        coord.finishProducers()
        vDrainer.await()
        aDrainer.await()

        assertEquals(256 * 1024, receivedVideo.get())
        assertEquals(32 * 1024, receivedAudio.get())

        // 2. VAULT_RAM_SKEW_GUARD triggers typed SabrFallbackToYtDlp when skew exceeds cap
        val tinyCoord = VortexYoutubeSabrDownloader.VaultDualQueueCoordinator(maxQueuedBytes = 64 * 1024L)
        try {
            tinyCoord.enqueueVideo(ByteArray(40 * 1024))
            tinyCoord.enqueueVideo(ByteArray(40 * 1024))
            fail("Expected SabrFallbackToYtDlp when VAULT_RAM_SKEW_GUARD exceeded")
        } catch (e: SabrFallbackToYtDlp) {
            assertTrue(e.reason.contains("VAULT_RAM_SKEW_GUARD"))
        } finally {
            tinyCoord.abortAndZero()
        }
    }

    @Test
    fun playerResponseParser_handlesHdrXtagsDrmAndLive() {
        val catalogJson = """
            {
              "videoDetails": {"videoId": "abc12345678", "title": "4K HDR Demo", "lengthSeconds": "120", "isLiveContent": false},
              "streamingData": {
                "serverAbrStreamingUrl": "https://rr1---sn-test.googlevideo.com/videoplayback",
                "adaptiveFormats": [
                  {
                    "itag": 315, "mimeType": "video/webm; codecs=\"vp9\"", "width": 3840, "height": 2160, "fps": 60,
                    "bitrate": 24000000, "lastModified": "1700000000",
                    "colorInfo": {"primaries": "COLOR_PRIMARIES_BT2020", "transferCharacteristics": "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084"}
                  },
                  {
                    "itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000,
                    "xtags": "acont=original:lang=en", "audioTrack": {"id": "en.4", "displayName": "English", "audioIsDefault": true}
                  },
                  {
                    "itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000,
                    "xtags": "acont=drc:drc=1:lang=en"
                  }
                ]
              }
            }
        """.trimIndent()

        val grp = YoutubePlayerResponseParser.parseToMediaGroup(
            catalogJson = catalogJson,
            pageUrl = "https://www.youtube.com/watch?v=abc12345678",
            hasSabrContext = true,
        )
        assertNotNull(grp)
        assertEquals(IdmMediaKind.YOUTUBE_SABR, grp!!.kind)
        assertEquals(1, grp.variants.size)
        val v4k = grp.variants.single()
        assertEquals("4K60", v4k.label)
        assertTrue(v4k.isHdr)
        assertEquals("VP9", v4k.codecFamily)
        assertEquals(2, grp.audioTracks.size)
        assertFalse(grp.audioTracks[0].isDrc)
        assertTrue(grp.audioTracks[1].isDrc)
    }
}
