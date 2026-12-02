package com.deniscerri.ytdl.playback.chapters

import com.deniscerri.ytdl.playback.model.PlaybackChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorBlockTest {

    @Test
    fun categoryParsing_mapsAllPrefixVariantsCaseInsensitivelyAndIgnoresRegularChapters() {
        assertEquals(SponsorBlockCategory.SPONSOR, SponsorBlockCategory.fromChapterTitle("[SponsorBlock]: Sponsor"))
        assertEquals(SponsorBlockCategory.SPONSOR, SponsorBlockCategory.fromChapterTitle("[sponsorblock]: sponsor"))
        assertEquals(SponsorBlockCategory.SELFPROMO, SponsorBlockCategory.fromChapterTitle("[SponsorBlock]: Unpaid/Self Promotion"))
        assertEquals(SponsorBlockCategory.INTERACTION, SponsorBlockCategory.fromChapterTitle("[SPONSORBLOCK]: Interaction Reminder"))
        assertEquals(SponsorBlockCategory.INTRO, SponsorBlockCategory.fromChapterTitle("[SponsorBlock]: Intermission/Intro Animation"))
        assertEquals(SponsorBlockCategory.OUTRO, SponsorBlockCategory.fromChapterTitle("[SponsorBlock]: Endcards/Credits"))
        assertEquals(SponsorBlockCategory.PREVIEW, SponsorBlockCategory.fromChapterTitle("[SponsorBlock]: Preview/Recap"))
        assertEquals(SponsorBlockCategory.FILLER, SponsorBlockCategory.fromChapterTitle("[SponsorBlock]: Filler Tangent/Jokes"))
        assertEquals(SponsorBlockCategory.MUSIC_OFFTOPIC, SponsorBlockCategory.fromChapterTitle("[SponsorBlock]: Music: Non-Music Section"))
        assertEquals(SponsorBlockCategory.POI_HIGHLIGHT, SponsorBlockCategory.fromChapterTitle("[SponsorBlock]: Highlight"))

        // Regular chapters without [SponsorBlock]: prefix must remain normal chapters
        assertNull(SponsorBlockCategory.fromChapterTitle("Intro"))
        assertNull(SponsorBlockCategory.fromChapterTitle("Outro"))
        assertNull(SponsorBlockCategory.fromChapterTitle("Sponsor Showcase & Review"))
        assertNull(SponsorBlockCategory.fromChapterTitle("Chapter 3: Non-Music Interlude"))
    }

    @Test
    fun revancedColorsAndButtonLabels_matchExactMapping() {
        assertEquals(0xFF00D400.toInt(), SponsorBlockCategory.SPONSOR.colorArgb)
        assertEquals("Skip sponsor", SponsorBlockCategory.SPONSOR.buttonLabel)

        assertEquals(0xFFFFFF00.toInt(), SponsorBlockCategory.SELFPROMO.colorArgb)
        assertEquals("Skip self-promo", SponsorBlockCategory.SELFPROMO.buttonLabel)

        assertEquals(0xFFCC00FF.toInt(), SponsorBlockCategory.INTERACTION.colorArgb)
        assertEquals("Skip reminder", SponsorBlockCategory.INTERACTION.buttonLabel)

        assertEquals(0xFF00FFFF.toInt(), SponsorBlockCategory.INTRO.colorArgb)
        assertEquals("Skip intro", SponsorBlockCategory.INTRO.buttonLabel)

        assertEquals(0xFF0202ED.toInt(), SponsorBlockCategory.OUTRO.colorArgb)
        assertEquals("Skip outro", SponsorBlockCategory.OUTRO.buttonLabel)

        assertEquals(0xFF008FD6.toInt(), SponsorBlockCategory.PREVIEW.colorArgb)
        assertEquals("Skip preview", SponsorBlockCategory.PREVIEW.buttonLabel)

        assertEquals(0xFF7300FF.toInt(), SponsorBlockCategory.FILLER.colorArgb)
        assertEquals("Skip filler", SponsorBlockCategory.FILLER.buttonLabel)

        assertEquals(0xFFFF9900.toInt(), SponsorBlockCategory.MUSIC_OFFTOPIC.colorArgb)
        assertEquals("Skip non-music", SponsorBlockCategory.MUSIC_OFFTOPIC.buttonLabel)

        assertEquals(0xFFFF1684.toInt(), SponsorBlockCategory.POI_HIGHLIGHT.colorArgb)
        assertEquals("Jump to highlight", SponsorBlockCategory.POI_HIGHLIGHT.buttonLabel)
        assertTrue(SponsorBlockCategory.POI_HIGHLIGHT.isJumpOnly)
    }

    @Test
    fun splitChaptersAndSponsors_separatesRegularChaptersFromSegmentsCleanly() {
        val raw = listOf(
            PlaybackChapter(0L, 15_000L, "Intro"),
            PlaybackChapter(15_000L, 45_000L, "[SponsorBlock]: Music: Non-Music Section"),
            PlaybackChapter(45_000L, 120_000L, "Verse 1"),
            PlaybackChapter(90_000L, 90_000L, "[SponsorBlock]: Highlight"),
            PlaybackChapter(120_000L, 150_000L, "[sponsorblock]: Unpaid/Self Promotion")
        )
        val (regular, sponsors) = ChapterRepository.splitChaptersAndSponsors(raw)
        assertEquals(listOf("Intro", "Verse 1"), regular.map { it.title })
        assertEquals(3, sponsors.size)
        assertEquals(SponsorBlockCategory.MUSIC_OFFTOPIC, sponsors[0].category)
        assertEquals(SponsorBlockCategory.POI_HIGHLIGHT, sponsors[1].category)
        assertEquals(SponsorBlockCategory.SELFPROMO, sponsors[2].category)
        assertEquals(3, sponsors.map { it.id }.distinct().size)
    }

    @Test
    fun cleanChapterTitle_stripsSponsorBlockPrefixWithoutRawTags() {
        assertEquals("Non-Music Section", SponsorBlockCategory.cleanChapterTitle("[SponsorBlock]: Music: Non-Music Section"))
        assertEquals("Unpaid/Self Promotion", SponsorBlockCategory.cleanChapterTitle("[SponsorBlock]: Unpaid/Self Promotion"))
        assertEquals("Normal Chapter", SponsorBlockCategory.cleanChapterTitle("Normal Chapter"))
    }
}
