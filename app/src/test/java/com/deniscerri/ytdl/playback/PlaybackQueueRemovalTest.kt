package com.deniscerri.ytdl.playback

import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackSource
import com.deniscerri.ytdl.playback.model.PlaybackType
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackQueueRemovalTest {

    @Test
    fun queueRemovalPlan_handlesActiveItemBatchDeletionAndPathNormalizationAtomically() {
        val q = listOf(
            PlaybackItem(
                mediaId = "dl:10",
                title = "Clip A",
                type = PlaybackType.VIDEO,
                source = PlaybackSource.DOWNLOAD,
                localUri = "file:///storage/emulated/0/Download/YTDLnis/Video/a.mp4",
            ),
            PlaybackItem(
                mediaId = "dl:20",
                title = "Clip B",
                type = PlaybackType.VIDEO,
                source = PlaybackSource.DOWNLOAD,
                localUri = "/storage/emulated/0/Download/YTDLnis/Video/b.mp4",
            ),
            PlaybackItem(
                mediaId = "local:30",
                title = "Clip C",
                type = PlaybackType.VIDEO,
                source = PlaybackSource.LOCAL,
                localUri = "content://media/external/video/media/30",
                extras = mapOf("filePath" to "/storage/emulated/0/Movies/c.mp4"),
            ),
            PlaybackItem(
                mediaId = "dl:40",
                title = "Clip D",
                type = PlaybackType.VIDEO,
                source = PlaybackSource.DOWNLOAD,
                localUri = "/storage/emulated/0/Download/YTDLnis/Video/d.mp4",
            ),
        )

        // 1. Deleting active video by raw path (matching file:// localUri) flags removedCurrent=true
        val deleteActive = PlaybackQueueRemovalHelper.computeQueueRemoval(
            queue = q,
            currentIndex = 0,
            mediaIds = emptySet(),
            pathsOrUris = setOf("/storage/emulated/0/Download/YTDLnis/Video/a.mp4"),
        )
        assertEquals(true, deleteActive.removedCurrent)
        assertEquals(setOf("dl:10"), deleteActive.removedIds)
        assertEquals(listOf("dl:20", "local:30", "dl:40"), deleteActive.remaining.map { it.mediaId })
        assertEquals(0, deleteActive.newCurrentIndex)

        // 2. Batch-deleting one item before currentIndex (via dl: id) and one after (via extras filePath)
        //    shifts currentIndex accurately in a single pass with removedCurrent=false.
        val batchNonCurrent = PlaybackQueueRemovalHelper.computeQueueRemoval(
            queue = q,
            currentIndex = 1,
            mediaIds = setOf("dl:10"),
            pathsOrUris = setOf("/storage/emulated/0/Movies/c.mp4"),
        )
        assertEquals(false, batchNonCurrent.removedCurrent)
        assertEquals(setOf("dl:10", "local:30"), batchNonCurrent.removedIds)
        assertEquals(listOf("dl:20", "dl:40"), batchNonCurrent.remaining.map { it.mediaId })
        assertEquals(0, batchNonCurrent.newCurrentIndex)

        // 3. Deleting all items leaves empty queue and currentIndex = -1
        val deleteAll = PlaybackQueueRemovalHelper.computeQueueRemoval(
            queue = q,
            currentIndex = 2,
            mediaIds = setOf("dl:10", "dl:20", "local:30", "dl:40"),
            pathsOrUris = emptySet(),
        )
        assertEquals(true, deleteAll.removedCurrent)
        assertEquals(0, deleteAll.remaining.size)
        assertEquals(-1, deleteAll.newCurrentIndex)
    }
}
