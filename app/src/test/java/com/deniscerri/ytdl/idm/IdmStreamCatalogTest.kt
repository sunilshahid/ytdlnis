package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.cb.ui.CbDetectedMedia
import com.deniscerri.ytdl.idm.manifest.IdmFilenameResolver
import com.deniscerri.ytdl.idm.manifest.IdmStreamCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdmStreamCatalogTest {

    @Test
    fun buildState_nestsChildHlsPlaylistUnderMasterAndComputesTopBadge() {
        val masterBody = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=4800000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2"
            1080p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2"
            720p.m3u8
        """.trimIndent()
        val child1080Body = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg1.ts
            #EXTINF:6.0,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val detected = listOf(
            CbDetectedMedia(
                url = "https://cdn.example.com/v/master.m3u8",
                kind = "HLS",
                isManifest = true,
                manifestBody = masterBody,
            ),
            CbDetectedMedia(
                url = "https://cdn.example.com/v/1080p.m3u8",
                kind = "HLS",
                isManifest = true,
                manifestBody = child1080Body,
            ),
        )

        val state = IdmStreamCatalog.buildState(
            pageUrl = "https://watch.example.com/video/123",
            pageTitle = "Cool Video",
            detectedMedia = detected,
        )

        assertEquals(1, state.groups.size)
        assertEquals(1, state.downloadableCount)
        assertFalse(state.hasDrmOnly)
        assertEquals("1080p", state.topQualityBadge)
        val group = state.groups.single()
        assertTrue(group.isResolved)
        assertEquals(2, group.variants.size)
        assertEquals(12.0, group.durationSec, 0.001)
        assertTrue(group.variants.first().estimatedSizeBytes > 0L)
    }

    @Test
    fun buildState_marksDrmOnlyWhenNoClearStreamExists() {
        val drmMpd = """
            <MPD type="static" mediaPresentationDuration="PT30S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation id="v1" width="1280" height="720" bandwidth="2000000" codecs="avc1.4d401f">
                    <BaseURL>https://drm.example.com/v.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val state = IdmStreamCatalog.buildState(
            pageUrl = "https://drm.example.com/watch",
            pageTitle = "Protected Movie",
            detectedMedia = listOf(
                CbDetectedMedia(
                    url = "https://drm.example.com/manifest.mpd",
                    kind = "DASH",
                    isManifest = true,
                    manifestBody = drmMpd,
                )
            ),
        )

        assertEquals(0, state.downloadableCount)
        assertTrue(state.hasDrmOnly)
    }

    @Test
    fun filenameResolver_sanitizesTraversalAndGenericManifestNames() {
        val safe = IdmFilenameResolver.resolve(
            preferredTitle = "My / Great: Video? *2027*",
            suggestedFilename = "master.m3u8",
            url = "https://cdn.example.com/path/master.m3u8",
            targetExt = "mp4",
        )
        assertEquals("My _ Great_ Video_ _2027.mp4", safe)

        val traversal = IdmFilenameResolver.resolve(
            preferredTitle = null,
            suggestedFilename = "../../etc/passwd.mp4",
            url = "https://cdn.example.com/x.mp4",
            targetExt = "mkv",
        )
        assertEquals("passwd.mkv", traversal)
    }

    @Test
    fun domAssist_mergesVimeoPlaylistJsonAndMultiResolutionPerQualityHls() {
        val vimeoPlaylistUrl = "https://vod-adaptive-ak.vimeocdn.com/exp=1999/v2/playlist/av/primary/playlist.json?omit=av1"
        val dom = com.deniscerri.ytdl.cb.ui.CbDomAssistResult(
            pageUrl = "https://vimeo.com/123456789",
            pageTitle = "Sample Vimeo Clip",
            videoElements = listOf(
                com.deniscerri.ytdl.cb.ui.CbDomVideoElement(src = vimeoPlaylistUrl, height = 0),
            ),
        )
        val vimeoState = IdmStreamCatalog.buildState(
            pageUrl = "https://vimeo.com/123456789",
            pageTitle = "Sample Vimeo Clip",
            detectedMedia = emptyList(),
            domAssist = dom,
        )
        assertEquals(1, vimeoState.groups.size)
        assertEquals(IdmMediaKind.DASH, vimeoState.groups.first().kind)
        assertTrue(vimeoPlaylistUrl in vimeoState.unresolvedManifestUrls)

        // Multi-resolution per-quality HLS discovered from runtime DOM merges with playing quality into 1 group
        val playing720Body = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            720p_index.m3u8
        """.trimIndent()
        val detectedPlaying = listOf(
            CbDetectedMedia(
                url = "https://cdn.example.com/720p/master.m3u8",
                kind = "HLS",
                isManifest = true,
                manifestBody = playing720Body,
                qualityHint = 720,
            ),
        )
        val multiResDom = com.deniscerri.ytdl.cb.ui.CbDomAssistResult(
            pageUrl = "https://videos.example.com/watch/42",
            pageTitle = "Multi Quality Video",
            videoElements = listOf(
                com.deniscerri.ytdl.cb.ui.CbDomVideoElement(src = "https://cdn.example.com/1080p/master.m3u8", height = 1080),
                com.deniscerri.ytdl.cb.ui.CbDomVideoElement(src = "https://cdn.example.com/720p/master.m3u8", height = 720),
                com.deniscerri.ytdl.cb.ui.CbDomVideoElement(src = "https://cdn.example.com/480p/master.m3u8", height = 480),
                com.deniscerri.ytdl.cb.ui.CbDomVideoElement(src = "https://cdn.example.com/240p/master.m3u8", height = 240),
            ),
        )
        val mergedState = IdmStreamCatalog.buildState(
            pageUrl = "https://videos.example.com/watch/42",
            pageTitle = "Multi Quality Video",
            detectedMedia = detectedPlaying,
            domAssist = multiResDom,
        )
        assertEquals(1, mergedState.groups.size)
        assertEquals(listOf(1080, 720, 480, 240), mergedState.groups.first().variants.map { it.height })
        assertEquals("1080p", mergedState.topQualityBadge)
    }
}
