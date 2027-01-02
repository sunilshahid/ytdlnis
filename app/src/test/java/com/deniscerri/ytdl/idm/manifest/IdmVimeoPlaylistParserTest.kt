package com.deniscerri.ytdl.idm.manifest

import com.deniscerri.ytdl.cb.ui.CbDetectedMedia
import com.deniscerri.ytdl.idm.IdmMediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdmVimeoPlaylistParserTest {

    private val sampleVimeoJson = """
        {
          "clip_id": "1041234567",
          "base_url": "../../",
          "video": [
            {
              "id": "v1080",
              "base_url": "sep/video/v1080/",
              "width": 1920,
              "height": 1080,
              "framerate": 29.97,
              "bitrate": 4500000,
              "codecs": "avc1.640028",
              "mime_type": "video/mp4",
              "duration": 180.0,
              "init_segment": "AAAAIGZ0eXBpc29t",
              "segments": [
                {"start": 0, "end": 6, "url": "chop/segment-1.m4s", "size": 1048576},
                {"start": 6, "end": 12, "url": "chop/segment-2.m4s", "size": 1100000}
              ]
            },
            {
              "id": "v720",
              "base_url": "sep/video/v720/",
              "width": 1280,
              "height": 720,
              "framerate": 29.97,
              "bitrate": 2200000,
              "codecs": "avc1.4d401f",
              "mime_type": "video/mp4",
              "duration": 180.0,
              "init_segment": "AAAAIGZ0eXBpc29t",
              "segments": [
                {"start": 0, "end": 6, "url": "chop/segment-1.m4s", "size": 524288}
              ]
            }
          ],
          "audio": [
            {
              "id": "a128",
              "base_url": "sep/audio/a128/",
              "bitrate": 128000,
              "codecs": "mp4a.40.2",
              "mime_type": "audio/mp4",
              "duration": 180.0,
              "init_segment": "AAAAIGZ0eXBkYXNo",
              "segments": [
                {"start": 0, "end": 6, "url": "chop/segment-1.m4s", "size": 96000}
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesVimeoSkyfirePlaylistIntoRankedDashManifest() {
        val manifestUrl = "https://skyfire.vimeocdn.com/cdn/v2/playlist/av/primary/playlist.json?sig=abc"
        val parsed = IdmDashParser.parse(sampleVimeoJson, manifestUrl)

        assertFalse(parsed.isLive)
        assertEquals(180.0, parsed.durationSec, 0.1)
        assertEquals(2, parsed.variants.size)
        assertEquals(1, parsed.audioTracks.size)

        val v1080 = parsed.variants.first { it.height == 1080 }
        assertEquals("H.264", v1080.codecFamily)
        assertEquals(30, v1080.fps)
        assertFalse(v1080.hasMuxedAudio)
        assertEquals(1048576L + 1100000L, v1080.exactSizeBytes)
        val plan = v1080.dashTrackPlan
        assertNotNull(plan)
        assertEquals("AAAAIGZ0eXBpc29t", plan!!.initDataBase64)
        assertEquals(2, plan.segments.size)
        assertEquals(
            "https://skyfire.vimeocdn.com/cdn/v2/playlist/sep/video/v1080/chop/segment-1.m4s",
            plan.segments[0].url,
        )

        val audio = parsed.audioTracks.first()
        assertEquals("AAC", audio.codecFamily)
        assertEquals(128, audio.bitrateKbps)
        assertEquals("AAAAIGZ0eXBkYXNo", audio.dashTrackPlan?.initDataBase64)
    }

    @Test
    fun streamCatalogBuildsDownloadableVimeoGroupWithBadge() {
        val manifestUrl = "https://skyfire.vimeocdn.com/cdn/v2/playlist/av/primary/playlist.json"
        val state = IdmStreamCatalog.buildState(
            pageUrl = "https://vimeo.com/1041234567",
            pageTitle = "The Boys and the Bees",
            detectedMedia = listOf(
                CbDetectedMedia(
                    url = manifestUrl,
                    kind = "DASH",
                    isManifest = true,
                    contentType = "application/vnd.vimeo.playlist+json",
                    manifestBody = sampleVimeoJson,
                )
            ),
        )
        assertEquals(1, state.downloadableCount)
        assertEquals("1080p", state.topQualityBadge)
        val group = state.groups.single()
        assertEquals(IdmMediaKind.DASH, group.kind)
        assertTrue(group.isResolved)
        assertEquals(1080, group.variants.first().height)
        assertEquals(720, group.variants[1].height)
    }

    @Test
    fun streamCatalogRanksFullAdaptiveStreamAboveLaterSmallProgressiveClip() {
        val manifestUrl = "https://skyfire.vimeocdn.com/cdn/v2/playlist/av/primary/playlist.json"
        val state = IdmStreamCatalog.buildState(
            pageUrl = "https://vimeo.com/1041234567",
            pageTitle = "Main Video",
            detectedMedia = listOf(
                CbDetectedMedia(
                    url = manifestUrl,
                    kind = "DASH",
                    isManifest = true,
                    contentType = "application/vnd.vimeo.playlist+json",
                    manifestBody = sampleVimeoJson,
                    detectedAtMs = 1_000L,
                ),
                CbDetectedMedia(
                    url = "https://cdn.example.com/small_clip.mp4",
                    kind = "VIDEO",
                    isManifest = false,
                    contentType = "video/mp4",
                    contentLength = 900_000L,
                    detectedAtMs = 5_000L,
                ),
            ),
        )
        assertEquals(2, state.groups.size)
        assertEquals(IdmMediaKind.DASH, state.groups.first().kind)
        assertEquals("1080p", state.topQualityBadge)
    }

    @Test
    fun streamCatalogConsolidatesPerQualityHlsPlaylistsIntoSingleGroup() {
        val state = IdmStreamCatalog.buildState(
            pageUrl = "https://video.example.com/watch/123",
            pageTitle = "Multi Quality Video",
            detectedMedia = listOf(
                CbDetectedMedia(
                    url = "https://cdn.example.com/hls/720P_4000K/master.m3u8",
                    kind = "HLS",
                    isManifest = true,
                    qualityHint = 720,
                    manifestBody = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\nindex.m3u8\n",
                ),
                CbDetectedMedia(
                    url = "https://cdn.example.com/hls/1080P_8000K/master.m3u8",
                    kind = "HLS",
                    isManifest = true,
                    qualityHint = 1080,
                ),
                CbDetectedMedia(
                    url = "https://cdn.example.com/hls/480P_1500K/master.m3u8",
                    kind = "HLS",
                    isManifest = true,
                    qualityHint = 480,
                ),
                CbDetectedMedia(
                    url = "https://cdn.example.com/hls/240P_600K/master.m3u8",
                    kind = "HLS",
                    isManifest = true,
                    qualityHint = 240,
                ),
            ),
        )
        assertEquals(1, state.groups.size)
        val grp = state.groups.single()
        assertEquals(IdmMediaKind.HLS, grp.kind)
        assertEquals(listOf(1080, 720, 480, 240), grp.variants.map { it.height })
        assertEquals("1080p", state.topQualityBadge)
    }

    @Test
    fun builds8kAnd4kVideoLabelsAccurately() {
        assertEquals("8K60", IdmHlsParser.buildVideoLabel(4320, 7680, 60, 30_000_000L))
        assertEquals("8K", IdmHlsParser.buildVideoLabel(4320, 7680, 30, 25_000_000L))
        assertEquals("4K60", IdmHlsParser.buildVideoLabel(2160, 3840, 60, 15_000_000L))
        assertEquals("5K", IdmHlsParser.buildVideoLabel(2880, 5120, 30, 18_000_000L))
    }
}
