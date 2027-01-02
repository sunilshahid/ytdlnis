package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.idm.manifest.IdmDashParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdmDashParserTest {

    @Test
    fun parse_segmentTemplateTimelineWithRepeatAndNegativeOne() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT20S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <SegmentTemplate timescale="1000" initialization="init_${'$'}RepresentationID${'$'}.mp4" media="seg_${'$'}RepresentationID${'$'}_${'$'}Time${'$'}.m4s">
                    <SegmentTimeline>
                      <S t="0" d="4000" r="2"/>
                      <S d="4000" r="-1"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v1080" width="1920" height="1080" frameRate="60000/1001" bandwidth="5000000" codecs="avc1.64002a"/>
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4" lang="en">
                  <SegmentTemplate timescale="1000" startNumber="1" duration="5000" initialization="a_init.mp4" media="a_${'$'}Number%03d${'$'}.m4s"/>
                  <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val parsed = IdmDashParser.parse(mpd, "https://dash.example.com/vod/manifest.mpd")
        assertFalse(parsed.isLive)
        assertEquals(20.0, parsed.durationSec, 0.001)
        assertEquals(1, parsed.variants.size)
        assertEquals(1, parsed.audioTracks.size)

        val v = parsed.variants.single()
        assertEquals(1080, v.height)
        assertEquals(60, v.fps)
        assertEquals("1080p60", v.label)
        assertEquals("H.264", v.codecFamily)
        assertNotNull(v.dashTrackPlan)
        assertEquals("https://dash.example.com/vod/init_v1080.mp4", v.dashTrackPlan?.initUrl)
        // r="2" produces 3 segments (0, 4000, 8000), r="-1" fills remaining 8000ms -> 2 segments (12000, 16000) = 5 total
        assertEquals(5, v.dashTrackPlan?.segments?.size)
        assertEquals("https://dash.example.com/vod/seg_v1080_0.m4s", v.dashTrackPlan?.segments?.get(0)?.url)
        assertEquals("https://dash.example.com/vod/seg_v1080_16000.m4s", v.dashTrackPlan?.segments?.get(4)?.url)

        val a = parsed.audioTracks.single()
        assertEquals("AAC", a.codecFamily)
        assertEquals(128, a.bitrateKbps)
        assertEquals(4, a.dashTrackPlan?.segments?.size)
        assertEquals("https://dash.example.com/vod/a_001.m4s", a.dashTrackPlan?.segments?.get(0)?.url)
        assertEquals("https://dash.example.com/vod/a_004.m4s", a.dashTrackPlan?.segments?.get(3)?.url)
    }

    @Test
    fun parse_segmentBaseAndWidevineDrmDetection() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT1M30S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/webm">
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation id="vp9_720" width="1280" height="720" bandwidth="1800000" codecs="vp09.00.31.08">
                    <BaseURL>https://cdn.example.com/video_720.webm</BaseURL>
                    <SegmentBase indexRange="0-999"/>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val parsed = IdmDashParser.parse(mpd, "https://cdn.example.com/manifest.mpd")
        assertEquals(90.0, parsed.durationSec, 0.001)
        assertEquals(IdmDrmStatus.DRM_WIDEVINE, parsed.manifestDrmStatus)
        val v = parsed.variants.single()
        assertEquals("VP9", v.codecFamily)
        assertEquals("mkv", v.containerHint)
        assertTrue(v.drmStatus.isBlocked)
        assertFalse(v.isDownloadable)
        assertTrue(v.dashTrackPlan?.isSingleFileBaseUrl == true)
        assertEquals("https://cdn.example.com/video_720.webm", v.dashTrackPlan?.singleFileUrl)
    }

    @Test
    fun parse_segmentListWithByteRanges() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT10S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <Representation id="r1" width="640" height="360" bandwidth="800000" codecs="avc1.42c01e">
                    <SegmentList timescale="1" duration="5">
                      <Initialization sourceURL="file.mp4" range="0-499"/>
                      <SegmentURL media="file.mp4" mediaRange="500-1499"/>
                      <SegmentURL media="file.mp4" mediaRange="1500-2999"/>
                    </SegmentList>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val parsed = IdmDashParser.parse(mpd, "https://example.com/m.mpd")
        val plan = parsed.variants.single().dashTrackPlan!!
        assertEquals("https://example.com/file.mp4", plan.initUrl)
        assertEquals(0L, plan.initRange?.start)
        assertEquals(499L, plan.initRange?.endInclusive)
        assertEquals(2, plan.segments.size)
        assertEquals(500L, plan.segments[0].byteRange?.start)
        assertEquals(2999L, plan.segments[1].byteRange?.endInclusive)
    }

    @Test
    fun parse_rejectsUnsafeDoctypeAndEntityXxe() {
        val doctypeMpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <MPD type="static" mediaPresentationDuration="PT10S"><Period/></MPD>
        """.trimIndent()
        var threwDoctype = false
        try {
            IdmDashParser.parse(doctypeMpd, "https://example.com/bad.mpd")
        } catch (_: SecurityException) {
            threwDoctype = true
        }
        assertTrue("Expected SecurityException for <!DOCTYPE", threwDoctype)

        val entityMpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!entity evil "boom">
            <MPD type="static" mediaPresentationDuration="PT10S"><Period/></MPD>
        """.trimIndent()
        var threwEntity = false
        try {
            IdmDashParser.parse(entityMpd, "https://example.com/bad2.mpd")
        } catch (_: SecurityException) {
            threwEntity = true
        }
        assertTrue("Expected SecurityException for <!ENTITY", threwEntity)
    }

    @Test
    fun parse_multiBitrateVodAndBbcStyleMpd() {
        val bbcStyleMpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT2M0S" minBufferTime="PT3.84S">
              <Period id="p0" start="PT0S">
                <AdaptationSet mimeType="video/mp4" contentType="video" segmentAlignment="true" startWithSAP="1">
                  <SegmentTemplate timescale="25" duration="96" startNumber="1" initialization="dash/${'$'}RepresentationID${'$'}.dash" media="dash/${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"/>
                  <Representation id="video=5070000" bandwidth="5070000" width="1920" height="1080" frameRate="50" codecs="avc3.64002A"/>
                  <Representation id="video=2812000" bandwidth="2812000" width="1280" height="720" frameRate="50" codecs="avc3.640020"/>
                  <Representation id="video=827000" bandwidth="827000" width="704" height="396" frameRate="25" codecs="avc3.4D401E"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio" lang="en" segmentAlignment="true">
                  <SegmentTemplate timescale="48000" duration="184320" startNumber="1" initialization="dash/${'$'}RepresentationID${'$'}.dash" media="dash/${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"/>
                  <Representation id="audio_eng=128000" bandwidth="128000" codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val parsed = IdmDashParser.parse(bbcStyleMpd, "https://vod-dash.example.net/stream/clip.mpd")
        assertFalse(parsed.isLive)
        assertEquals(120.0, parsed.durationSec, 0.001)
        assertEquals(3, parsed.variants.size)
        assertEquals(1, parsed.audioTracks.size)

        val top = parsed.variants.maxByOrNull { it.height }!!
        assertEquals(1080, top.height)
        assertEquals(50, top.fps)
        assertEquals("https://vod-dash.example.net/stream/dash/video=5070000.dash", top.dashTrackPlan?.initUrl)
        assertTrue((top.dashTrackPlan?.segments?.size ?: 0) >= 30)
        assertEquals("https://vod-dash.example.net/stream/dash/video=5070000-1.m4s", top.dashTrackPlan?.segments?.first()?.url)
        assertEquals("AAC", parsed.audioTracks.single().codecFamily)
    }
}
