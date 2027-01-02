package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.idm.manifest.IdmHlsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdmHlsParserTest {

    @Test
    fun parseMultivariant_extractsVariantsAudioSubtitlesAndRelativeUrls() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio/en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="Spanish",LANGUAGE="es",DEFAULT=NO,URI="audio/es.m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English CC",LANGUAGE="en",URI="subs/en.vtt"
            #EXT-X-STREAM-INF:BANDWIDTH=6200000,AVERAGE-BANDWIDTH=5800000,RESOLUTION=1920x1080,FRAME-RATE=59.94,CODECS="avc1.64002a,mp4a.40.2",AUDIO="aac"
            video/1080p60/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="aac"
            https://cdn.example.com/alt/720p.m3u8
        """.trimIndent()

        val parsed = IdmHlsParser.parse(m3u8, "https://media.example.com/streams/master.m3u8")
        assertTrue(parsed is IdmHlsParser.ParsedHls.Master)
        val master = (parsed as IdmHlsParser.ParsedHls.Master).playlist

        assertEquals(2, master.variants.size)
        val v1080 = master.variants[0]
        assertEquals(1920, v1080.width)
        assertEquals(1080, v1080.height)
        assertEquals(60, v1080.fps)
        assertEquals("1080p60", v1080.label)
        assertEquals("H.264", v1080.codecFamily)
        assertEquals(5_800_000L, v1080.bandwidthBps)
        assertEquals("https://media.example.com/streams/video/1080p60/index.m3u8", v1080.mediaPlaylistUrl)
        assertEquals("aac", v1080.audioGroupId)
        assertFalse(v1080.hasMuxedAudio)
        assertEquals(IdmDrmStatus.NONE, v1080.drmStatus)

        assertEquals(2, master.audioTracks.size)
        assertEquals("https://media.example.com/streams/audio/en.m3u8", master.audioTracks[0].mediaUrl)
        assertTrue(master.audioTracks[0].isDefault)
        assertEquals("en", master.audioTracks[0].language)

        assertEquals(1, master.subtitleTracks.size)
        assertEquals("https://media.example.com/streams/subs/en.vtt", master.subtitleTracks[0].url)
    }

    @Test
    fun parseMediaPlaylist_supportsAes128InitMapAndByteRange() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:10
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
            #EXT-X-KEY:METHOD=AES-128,URI="keys/k1.key",IV=0x0000000000000000000000000000000a
            #EXTINF:6.006,
            #EXT-X-BYTERANGE:1000@720
            seg.m4s
            #EXTINF:5.5,
            #EXT-X-BYTERANGE:1200
            seg.m4s
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:4.0,
            tail.m4s
            #EXT-X-ENDLIST
        """.trimIndent()

        val parsed = IdmHlsParser.parse(m3u8, "https://cdn.example.com/v/index.m3u8")
        assertTrue(parsed is IdmHlsParser.ParsedHls.Media)
        val pl = (parsed as IdmHlsParser.ParsedHls.Media).playlist

        assertFalse(pl.isLive)
        assertTrue(pl.hasInitMap)
        assertEquals(IdmDrmStatus.HLS_AES_128, pl.drmStatus)
        assertEquals(10L, pl.mediaSequence)
        assertEquals(3, pl.segments.size)
        assertEquals(15.506, pl.totalDurationSec, 0.001)

        val seg0 = pl.segments[0]
        assertEquals("https://cdn.example.com/v/seg.m4s", seg0.url)
        assertEquals(10L, seg0.sequence)
        assertEquals(720L, seg0.byteRange?.start)
        assertEquals(1719L, seg0.byteRange?.endInclusive)
        assertEquals("https://cdn.example.com/v/init.mp4", seg0.initMapUrl)
        assertEquals(0L, seg0.initMapRange?.start)
        assertEquals(719L, seg0.initMapRange?.endInclusive)
        assertEquals("AES-128", seg0.keyInfo?.method)
        assertEquals("https://cdn.example.com/v/keys/k1.key", seg0.keyInfo?.uri)

        val seg1 = pl.segments[1]
        assertEquals(1720L, seg1.byteRange?.start)
        assertEquals(2919L, seg1.byteRange?.endInclusive)

        val seg2 = pl.segments[2]
        assertNull(seg2.keyInfo)
    }

    @Test
    fun parseMediaPlaylist_flagsLiveAndSampleAesDrm() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT="com.apple.streamingkeydelivery",URI="skd://key123"
            #EXTINF:4.0,
            live_1.ts
        """.trimIndent()

        val pl = IdmHlsParser.parseMediaPlaylist(m3u8, "https://live.example.com/stream.m3u8")
        assertTrue(pl.isLive)
        assertEquals(IdmDrmStatus.DRM_FAIRPLAY, pl.drmStatus)
        assertTrue(pl.drmStatus.isBlocked)
        assertNotNull(pl.segments.single().keyInfo)
    }

    @Test
    fun parseMediaPlaylist_detectsAudioOnlyMp3AndOpusStreams() {
        val mp3M3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:9.978,
            https://cf-hls-media.example.com/media/0/159744/track.128.mp3?Policy=abc&Signature=xyz
            #EXTINF:9.978,
            https://cf-hls-media.example.com/media/159745/319488/track.128.mp3?Policy=abc&Signature=xyz
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsedMp3 = IdmHlsParser.parse(mp3M3u8, "https://cf-hls-media.example.com/playlist.m3u8")
        assertTrue(parsedMp3 is IdmHlsParser.ParsedHls.Media)
        val mp3Pl = (parsedMp3 as IdmHlsParser.ParsedHls.Media).playlist
        assertTrue(mp3Pl.isAudioOnly)
        assertEquals("MP3", mp3Pl.inferredAudioCodec)

        val opusM3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            chunk_0.opus?token=1
            #EXTINF:10.0,
            chunk_1.opus?token=1
            #EXT-X-ENDLIST
        """.trimIndent()
        val opusPl = IdmHlsParser.parseMediaPlaylist(opusM3u8, "https://audio.example.com/opus.m3u8")
        assertTrue(opusPl.isAudioOnly)
        assertEquals("OPUS", opusPl.inferredAudioCodec)
    }

    @Test
    fun parseMultivariant_classifiesAudioOnlyStreamInfIntoAudioTracks() {
        val masterAudioOnly = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS="mp4a.40.2"
            audio_aac.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=96000,CODECS="opus"
            audio_opus.m3u8
        """.trimIndent()
        val parsed = IdmHlsParser.parse(masterAudioOnly, "https://audio.example.com/master.m3u8")
        assertTrue(parsed is IdmHlsParser.ParsedHls.Master)
        val master = (parsed as IdmHlsParser.ParsedHls.Master).playlist
        assertTrue(master.variants.isEmpty())
        assertEquals(2, master.audioTracks.size)
        assertEquals("AAC", master.audioTracks[0].codecFamily)
        assertEquals("OPUS", master.audioTracks[1].codecFamily)
    }
}
