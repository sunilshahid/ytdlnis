package com.deniscerri.ytdl.ui.play

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.playback.LikedStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.PlaybackLauncher
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.search.HybridSearchCoordinator
import com.deniscerri.ytdl.search.MediaSearchIndexer
import com.deniscerri.ytdl.ui.common.MediaViewOptionsSheet
import com.deniscerri.ytdl.ui.compose.host.ComposeFragment
import com.deniscerri.ytdl.ui.compose.play.PlayDestination
import com.deniscerri.ytdl.ui.compose.play.PlayScreen
import com.deniscerri.ytdl.ui.play.device.DeviceField
import com.deniscerri.ytdl.ui.play.device.DeviceFilesPrefs
import com.deniscerri.ytdl.ui.play.device.DeviceFolder
import com.deniscerri.ytdl.ui.play.device.DeviceLayoutMode
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.ui.play.device.DeviceMediaRepository
import com.deniscerri.ytdl.ui.play.device.DevicePermissions
import com.deniscerri.ytdl.ui.play.device.DevicePlayStatus
import com.deniscerri.ytdl.ui.play.device.DeviceShowMode
import com.deniscerri.ytdl.ui.play.device.DeviceSort
import com.deniscerri.ytdl.ui.play.device.detailParts
import com.deniscerri.ytdl.ui.play.device.groupDeviceFolders
import com.deniscerri.ytdl.ui.play.device.sortDeviceFolders
import com.deniscerri.ytdl.ui.play.device.sortDeviceMedia
import com.deniscerri.ytdl.util.Extensions.convertToTimestamp
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.vault.ingest.VaultImporter
import com.deniscerri.ytdl.vault.ui.VaultImportActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Play / Media Library Fragment (Phase 6a).
 * Migrated to Jetpack Compose from fragment_play.xml.
 */
class PlayFragment : ComposeFragment() {

    private lateinit var deviceRepository: DeviceMediaRepository
    private var historyByPath: Map<String, HistoryItem> = emptyMap()
    private var downloadItemsById: Map<Long, HistoryItem> = emptyMap()
    private var deviceLoadJob: Job? = null
    private var deviceLoadGeneration = 0

    private var destination by mutableStateOf(PlayDestination.HOME)
    private var searchQuery by mutableStateOf("")
    private var selectedFolder by mutableStateOf<String?>(null)
    private var deviceItems by mutableStateOf<List<DeviceMedia>>(emptyList())
    private var hasDevicePermission by mutableStateOf(false)

    // Play view options
    private var playLayoutMode by mutableStateOf(DeviceLayoutMode.LIST)
    private var playSort by mutableStateOf(PlaySort.DATE)
    private var playDescending by mutableStateOf(true)
    private var playFields by mutableStateOf(PlayViewPrefs.defaultFields)

    // Device view options
    private var deviceShowMode by mutableStateOf(DeviceShowMode.FOLDERS)
    private var deviceLayoutMode by mutableStateOf(DeviceLayoutMode.LIST)
    private var deviceSort by mutableStateOf(DeviceSort.DATE)
    private var deviceNewestFirst by mutableStateOf(true)
    private var deviceFields by mutableStateOf<Set<DeviceField>>(emptySet())
    private var deviceShowCarousel by mutableStateOf(false)
    private var devicePrefsSignature: String = ""
    private var filePresenceRefreshTick by mutableIntStateOf(0)

    private val devicePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (!isAdded) return@registerForActivityResult
        checkDevicePermissions()
        if (hasDevicePermission) {
            loadDeviceMedia(force = true)
        }
    }

    private val vaultImportLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (!isAdded) return@registerForActivityResult
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            filePresenceRefreshTick++
            com.deniscerri.ytdl.ui.compose.downloads.invalidateHistoryFilePresenceCache()
            loadDeviceMedia(force = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlaybackController.init(requireContext())
        LikedStore.init(requireContext())
        deviceRepository = DeviceMediaRepository(requireContext())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        parentFragmentManager.setFragmentResultListener(
            MediaViewOptionsSheet.REQUEST_PLAY,
            viewLifecycleOwner
        ) { _, _ ->
            // Let the View Options bottom sheet clear before flipping List↔Grid so the morph plays visibly
            viewLifecycleOwner.lifecycleScope.launch {
                kotlinx.coroutines.delay(130L)
                if (isAdded) refreshPlayPreferences()
            }
        }
        parentFragmentManager.setFragmentResultListener(
            MediaViewOptionsSheet.REQUEST_DEVICE,
            viewLifecycleOwner
        ) { _, _ ->
            viewLifecycleOwner.lifecycleScope.launch {
                kotlinx.coroutines.delay(130L)
                if (isAdded && refreshDevicePreferences()) {
                    loadDeviceMedia(force = true)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isAdded) return
        (activity as? MainActivity)?.showBottomNavigation()
        filePresenceRefreshTick++
        checkDevicePermissions()
        refreshPlayPreferences()
        refreshDevicePreferences()
        if (hasDevicePermission) {
            loadDeviceMedia(force = true)
        }
    }

    override fun onDestroy() {
        deviceLoadJob?.cancel()
        super.onDestroy()
    }

    private fun checkDevicePermissions() {
        if (!isAdded) return
        hasDevicePermission = DevicePermissions.hasAudio(requireContext()) ||
            DevicePermissions.hasVideo(requireContext())
    }

    private fun refreshPlayPreferences() {
        if (!isAdded) return
        val context = requireContext()
        playLayoutMode = PlayViewPrefs.layout(context)
        playSort = PlayViewPrefs.sort(context)
        playDescending = PlayViewPrefs.descending(context)
        playFields = PlayViewPrefs.fields(context)
    }

    private fun refreshDevicePreferences(): Boolean {
        if (!isAdded) return false
        val context = requireContext()
        val show = DeviceFilesPrefs.showMode(context)
        val layout = DeviceFilesPrefs.layout(context)
        val sort = DeviceFilesPrefs.sort(context)
        val newest = DeviceFilesPrefs.newestFirst(context)
        val fields = DeviceFilesPrefs.fields(context)
        val carousel = DeviceFilesPrefs.showCarousel(context)
        val folder = DeviceFilesPrefs.folderPath(context).orEmpty()
        val signature = "$show|$layout|$sort|$newest|${fields.sortedBy { it.name }}|$carousel|$folder"
        val changed = signature != devicePrefsSignature
        devicePrefsSignature = signature
        deviceShowMode = show
        deviceLayoutMode = layout
        deviceSort = sort
        deviceNewestFirst = newest
        deviceFields = fields
        deviceShowCarousel = carousel
        return changed
    }

    private fun loadDeviceMedia(force: Boolean = false) {
        if (!isAdded || !hasDevicePermission) return
        val context = requireContext()
        if (!force && deviceItems.isNotEmpty() && deviceLoadJob?.isActive == true) return
        deviceLoadJob?.cancel()
        val folder = DeviceFilesPrefs.folderPath(context)
        val needsFrameRate = DeviceField.FRAME_RATE in deviceFields || deviceSort == DeviceSort.FRAME_RATE
        val generation = ++deviceLoadGeneration

        deviceLoadJob = lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    deviceRepository.load(
                        folder,
                        includeAudio = DevicePermissions.hasAudio(context),
                        includeVideo = DevicePermissions.hasVideo(context)
                    )
                }.getOrDefault(emptyList())
            }
            if (!isAdded || generation != deviceLoadGeneration) return@launch
            deviceItems = loaded
            MediaSearchIndexer.indexDeviceMediaAsync(context, loaded)

            val needsMeta = loaded.any { media ->
                media.filePath != null &&
                    (media.durationMs == 0L || media.artist.isNullOrBlank() ||
                        (media.type == PlaybackType.VIDEO && media.width == 0))
            }
            val needsFrames = needsFrameRate && loaded.any { it.type == PlaybackType.VIDEO }
            if (!needsMeta && !needsFrames) return@launch

            val enriched = withContext(Dispatchers.IO) {
                var current = loaded
                if (needsMeta) current = deviceRepository.enrichMetadata(current)
                if (needsFrames) current = deviceRepository.enrichFrameRates(current)
                current
            }
            if (!isAdded || generation != deviceLoadGeneration) return@launch
            deviceItems = enriched
            MediaSearchIndexer.indexDeviceMediaAsync(context, enriched)
        }
    }

    private fun playbackItemFor(media: DeviceMedia): PlaybackItem {
        val base = media.toPlaybackItem()
        val localPath = base.localUri?.takeIf { it.startsWith("file://") }?.removePrefix("file://")
        val path: String = media.filePath ?: localPath ?: return base
        val absolute = File(path).absolutePath
        val history = historyByPath[absolute.lowercase()] ?: return base
        val historyItem = PlaybackItem.fromHistory(history)
        val preferDeviceTags = history.author.isBlank() && !media.artist.isNullOrBlank()
        return historyItem.copy(
            title = if (preferDeviceTags) media.title else historyItem.title,
            artist = historyItem.artist ?: media.artist,
            album = historyItem.album ?: media.album,
            durationMs = base.durationMs ?: history.durationMsOf(),
            localUri = base.localUri,
            extras = base.extras
        )
    }

    private fun HistoryItem.durationMsOf(): Long? {
        val parsed = runCatching { duration.convertToTimestamp() }.getOrDefault(0L)
        return parsed.takeIf { it > 0 }
    }

    private fun playDeviceMedia(media: DeviceMedia, queue: List<DeviceMedia>) {
        val item = playbackItemFor(media)
        val playbackState = PlaybackController.state.value
        if (playbackState.currentItem?.mediaId == item.mediaId) {
            PlaybackLauncher.openPlayer(requireContext(), item)
            return
        }
        val filteredQueue = if (media.type == PlaybackType.AUDIO) {
            queue.filter { it.type == PlaybackType.AUDIO }
        } else {
            queue
        }.ifEmpty { listOf(media) }

        val existingIndex = playbackState.queue.indexOfFirst { it.mediaId == item.mediaId }
        if (existingIndex >= 0) {
            PlaybackController.playAt(existingIndex)
            PlaybackLauncher.openPlayer(requireContext(), item)
            return
        }
        val items = filteredQueue.map { playbackItemFor(it) }
        val index = filteredQueue.indexOfFirst { it.mediaId == media.mediaId }.coerceAtLeast(0)
        PlaybackLauncher.playAll(requireContext(), items, index)
    }

    private fun openViewOptionsSheet() {
        if (!isAdded) return
        if (parentFragmentManager.findFragmentByTag(MediaViewOptionsSheet.TAG) != null) return
        val mode = if (destination == PlayDestination.DEVICE) {
            MediaViewOptionsSheet.Mode.DEVICE
        } else {
            MediaViewOptionsSheet.Mode.PLAY
        }
        MediaViewOptionsSheet.newInstance(mode).show(parentFragmentManager, MediaViewOptionsSheet.TAG)
    }

    private fun clearCurrentDestinationHistory() {
        val ctx = context ?: return
        when (destination) {
            PlayDestination.RECENT -> {
                lifecycleScope.launch(Dispatchers.IO) {
                    DBManager.getInstance(ctx.applicationContext).playbackHistoryDao.deleteAll()
                }
            }
            PlayDestination.LIKED -> {
                LikedStore.clear()
            }
            else -> Unit
        }
    }

    private fun resolveLocalVideoMoveTarget(item: PlaybackItem): Pair<String?, Uri?>? {
        if (item.type != PlaybackType.VIDEO) return null
        val local = item.localUri
        if (!local.isNullOrBlank()) {
            val parsed = runCatching { Uri.parse(local) }.getOrNull()
            when {
                parsed?.scheme == "content" -> return null to parsed
                parsed?.scheme == "file" -> {
                    val p = parsed.path
                    if (!p.isNullOrBlank() && File(p).exists()) return p to null
                }
                !local.contains("://") && File(local).exists() -> return local to null
            }
        }
        val dlId = item.mediaId.removePrefix("dl:").toLongOrNull() ?: return null
        val path = downloadItemsById[dlId]
            ?.downloadPath
            ?.firstOrNull { File(it).exists() }
            ?: return null
        return path to null
    }

    private fun movePlaybackItemsToVault(items: List<PlaybackItem>) {
        val ctx = context ?: return
        val requests = items.mapNotNull { item ->
            val target = resolveLocalVideoMoveTarget(item) ?: return@mapNotNull null
            VaultImporter.MoveSourceRequest(
                title = item.title,
                filePath = target.first,
                contentUri = target.second,
                originalFileName = target.first?.let { p -> File(p).name },
                durationMs = item.durationMs ?: 0L,
                playbackMediaId = item.mediaId,
                historyId = item.mediaId.removePrefix("dl:").toLongOrNull()
                    ?: target.first?.let { p -> historyByPath[File(p).absolutePath.lowercase()]?.id }
            )
        }
        if (requests.isEmpty()) {
            Toast.makeText(ctx, R.string.vault_no_local_videos_selected, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = if (requests.size == 1) {
            val r = requests.first()
            VaultImportActivity.createIntent(
                context = ctx,
                title = r.title,
                filePath = r.filePath,
                contentUri = r.contentUri,
                originalFileName = r.originalFileName,
                durationMs = r.durationMs,
                playbackMediaId = r.playbackMediaId,
                historyId = r.historyId
            )
        } else {
            VaultImportActivity.createBatchIntent(ctx, requests)
        }
        vaultImportLauncher.launch(intent)
    }

    private fun moveDeviceMediaToVault(targets: List<DeviceMedia>) {
        val ctx = context ?: return
        val videos = targets.filter { it.type == PlaybackType.VIDEO }
        if (videos.isEmpty()) {
            Toast.makeText(ctx, R.string.device_files_no_videos_selected, Toast.LENGTH_SHORT).show()
            return
        }
        val requests = videos.map { media ->
            val mediaId = playbackItemFor(media).mediaId
            VaultImporter.MoveSourceRequest(
                title = media.title,
                filePath = media.filePath,
                contentUri = media.contentUri,
                originalFileName = media.filePath?.let { File(it).name } ?: media.displayName,
                mimeType = media.mimeType,
                durationMs = media.durationMs,
                sizeBytes = media.sizeBytes,
                width = media.width,
                height = media.height,
                playbackMediaId = mediaId,
                historyId = media.filePath?.let { p -> historyByPath[File(p).absolutePath.lowercase()]?.id }
            )
        }
        val intent = if (requests.size == 1) {
            val r = requests.first()
            VaultImportActivity.createIntent(
                context = ctx,
                title = r.title,
                filePath = r.filePath,
                contentUri = r.contentUri,
                originalFileName = r.originalFileName,
                mimeType = r.mimeType,
                durationMs = r.durationMs,
                sizeBytes = r.sizeBytes,
                width = r.width,
                height = r.height,
                playbackMediaId = r.playbackMediaId,
                historyId = r.historyId
            )
        } else {
            VaultImportActivity.createBatchIntent(ctx, requests)
        }
        vaultImportLauncher.launch(intent)
    }

    private fun deletePlaybackItems(dest: PlayDestination, targets: List<PlaybackItem>) {
        val ctx = context?.applicationContext ?: return
        if (targets.isEmpty()) return
        lifecycleScope.launch(Dispatchers.IO) {
            val db = DBManager.getInstance(ctx)
            var fileDeletedCount = 0
            val removedIds = mutableSetOf<String>()
            val removedPaths = mutableSetOf<String>()
            when (dest) {
                PlayDestination.LIKED -> {
                    targets.forEach { LikedStore.remove(it.mediaId) }
                }
                PlayDestination.RECENT -> {
                    targets.forEach { db.playbackHistoryDao.delete(it.mediaId) }
                }
                PlayDestination.HOME -> {
                    for (item in targets) {
                        removedIds.add(item.mediaId)
                        val dlId = item.mediaId.removePrefix("dl:").toLongOrNull()
                        val historyItem = dlId?.let { downloadItemsById[it] }
                        val localPaths = buildList {
                            historyItem?.downloadPath?.let { addAll(it) }
                            item.localUri?.let { uri ->
                                if (uri.startsWith("file://")) add(uri.removePrefix("file://"))
                                else if (!uri.contains("://")) add(uri)
                            }
                        }.distinct()
                        localPaths.forEach { path ->
                            removedPaths.add(path)
                            runCatching {
                                FileUtil.deleteFile(path)
                                if (!File(path).exists()) fileDeletedCount++
                            }
                        }
                        // Keep the Downloads (historyDao) row intact so Downloads greys it out
                        // as missing on disk (matching Device Files), while Play Home hides it
                        // because downloadQueue filters on FileUtil.exists(path).
                        db.playbackHistoryDao.delete(item.mediaId)
                        LikedStore.remove(item.mediaId)
                    }
                }
                PlayDestination.DEVICE -> Unit
            }
            withContext(Dispatchers.Main) {
                if (dest == PlayDestination.HOME && (removedIds.isNotEmpty() || removedPaths.isNotEmpty())) {
                    PlaybackController.removeByMediaIdsOrPaths(removedIds, removedPaths)
                }
                if (!isAdded) return@withContext
                filePresenceRefreshTick++
                com.deniscerri.ytdl.ui.compose.downloads.invalidateHistoryFilePresenceCache()
                (activity as? MainActivity)?.showBottomBarDock()
                if (dest == PlayDestination.HOME) {
                    loadDeviceMedia(force = true)
                    if (targets.size == 1 && fileDeletedCount > 0) {
                        Toast.makeText(requireContext(), R.string.delete_device_file_done, Toast.LENGTH_SHORT).show()
                    } else if (fileDeletedCount > 1) {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.delete_device_files_done_multi, fileDeletedCount),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    private fun deleteDeviceMediaItems(targets: List<DeviceMedia>) {
        val ctx = context?.applicationContext ?: return
        if (targets.isEmpty()) return
        lifecycleScope.launch(Dispatchers.IO) {
            var deletedCount = 0
            val removedIds = mutableSetOf<String>()
            val removedPaths = mutableSetOf<String>()
            for (media in targets) {
                val canonicalId = playbackItemFor(media).mediaId
                val deleted = runCatching {
                    val path = media.filePath
                    if (!path.isNullOrBlank()) {
                        FileUtil.deleteFile(path)
                        !File(path).exists()
                    } else {
                        ctx.contentResolver.delete(media.contentUri, null, null) > 0
                    }
                }.getOrDefault(false)
                if (deleted) {
                    deletedCount++
                    removedIds.add(media.mediaId)
                    removedIds.add(canonicalId)
                    media.filePath?.let { removedPaths.add(it) }
                    removedPaths.add(media.contentUri.toString())
                    LikedStore.remove(canonicalId)
                }
            }
            withContext(Dispatchers.Main) {
                if (removedIds.isNotEmpty() || removedPaths.isNotEmpty()) {
                    PlaybackController.removeByMediaIdsOrPaths(removedIds, removedPaths)
                }
                if (!isAdded) return@withContext
                val msg = when {
                    deletedCount == 0 -> getString(R.string.delete_device_file_failed)
                    targets.size == 1 -> getString(R.string.delete_device_file_done)
                    deletedCount == targets.size ->
                        getString(R.string.delete_device_files_done_multi, deletedCount)
                    else ->
                        getString(R.string.delete_device_files_partial, deletedCount, targets.size)
                }
                Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                if (deletedCount > 0) {
                    filePresenceRefreshTick++
                    com.deniscerri.ytdl.ui.compose.downloads.invalidateHistoryFilePresenceCache()
                    (activity as? MainActivity)?.showBottomBarDock()
                    loadDeviceMedia(force = true)
                }
            }
        }
    }

    private data class PlayPlaybackSummary(
        val currentItem: PlaybackItem? = null,
        val playing: Boolean = false,
        val queueIds: Set<String> = emptySet(),
    )

    @Composable
    override fun Content() {
        val context = requireContext()
        val db = remember { DBManager.getInstance(context) }
        LaunchedEffect(Unit) {
            MediaSearchIndexer.ensureHistoryBackfilledAsync(context)
        }
        val searchIndexRevision by MediaSearchIndexer.indexRevision.collectAsStateWithLifecycle()
        val playbackSummaryFlow = remember {
            PlaybackController.state
                .map { s ->
                    PlayPlaybackSummary(
                        currentItem = s.currentItem,
                        playing = s.playing,
                        queueIds = if (s.queue.isEmpty()) emptySet() else s.queue.mapTo(HashSet(s.queue.size)) { it.mediaId },
                    )
                }
                .distinctUntilChanged()
        }
        val playbackSummary by playbackSummaryFlow.collectAsStateWithLifecycle(
            initialValue = PlayPlaybackSummary(),
            minActiveState = Lifecycle.State.RESUMED,
        )
        val likedItems by LikedStore.items.collectAsStateWithLifecycle(
            minActiveState = Lifecycle.State.RESUMED,
        )

        val recentHistory by remember {
            db.playbackHistoryDao.getRecent(100).distinctUntilChanged { old, new ->
                old.size == new.size && old.indices.all { i ->
                    val a = old[i]
                    val b = new[i]
                    a.mediaId == b.mediaId &&
                        a.lastPlayedAt == b.lastPlayedAt &&
                        a.title == b.title &&
                        a.artworkUri == b.artworkUri
                }
            }
        }.collectAsStateWithLifecycle(initialValue = emptyList(), minActiveState = Lifecycle.State.RESUMED)
        val downloadHistory by remember { db.historyDao.getAllHistory() }
            .collectAsStateWithLifecycle(initialValue = emptyList(), minActiveState = Lifecycle.State.RESUMED)

        val deviceByPath = remember(deviceItems) {
            deviceItems.mapNotNull { media ->
                media.filePath?.let { File(it).absolutePath.lowercase() to media }
            }.toMap()
        }

        val downloadQueue by produceState(
            initialValue = emptyList<PlaybackItem>(),
            downloadHistory,
            deviceByPath,
            filePresenceRefreshTick
        ) {
            val result = withContext(Dispatchers.IO) {
                // Probe FileUtil.exists() ONCE per item (instead of 3x across filter/byPath/map)
                // so the Play tab renders its first screen up to 3x faster on cold launches.
                val seenUrls = HashSet<String>()
                val resolved = ArrayList<Pair<HistoryItem, String>>(minOf(downloadHistory.size, 200))
                for (history in downloadHistory) {
                    if (history.type != DownloadType.audio && history.type != DownloadType.video) continue
                    if (!seenUrls.add(history.url)) continue
                    val existingPath = history.downloadPath.firstOrNull { path ->
                        path.isNotBlank() && FileUtil.exists(path)
                    } ?: continue
                    resolved.add(history to existingPath)
                    if (resolved.size >= 200) break
                }

                val byPath = HashMap<String, HistoryItem>(resolved.size)
                val byId = HashMap<Long, HistoryItem>(resolved.size)
                val mapped = ArrayList<PlaybackItem>(resolved.size)
                for ((history, existingPath) in resolved) {
                    val lowerAbs = runCatching { File(existingPath).absolutePath.lowercase() }.getOrNull()
                    if (!lowerAbs.isNullOrEmpty()) {
                        byPath[lowerAbs] = history
                    }
                    byId[history.id] = history
                    val base = PlaybackItem.fromHistory(history)
                    val deviceMatch = lowerAbs?.let { deviceByPath[it] }
                    mapped.add(
                        if (deviceMatch != null && base.artist.isNullOrBlank() && !deviceMatch.artist.isNullOrBlank()) {
                            base.copy(
                                title = deviceMatch.title.ifBlank { base.title },
                                artist = deviceMatch.artist,
                                album = base.album ?: deviceMatch.album,
                                durationMs = base.durationMs ?: deviceMatch.durationMs.takeIf { it > 0L }
                            )
                        } else {
                            base
                        }
                    )
                }
                if (mapped.isNotEmpty()) {
                    PlaybackArtworkLoader.prefetchFirstScreen(
                        context = context,
                        entries = mapped.take(10).map { it.artworkUri to it.localUri },
                        maxItems = 10,
                    )
                }
                Triple(byPath, byId, mapped)
            }
            historyByPath = result.first
            downloadItemsById = result.second
            value = result.third
        }

        val recentQueue by produceState(
            initialValue = emptyList<PlaybackItem>(),
            recentHistory,
            deviceByPath,
            filePresenceRefreshTick
        ) {
            value = withContext(Dispatchers.IO) {
                val items = recentHistory.mapNotNull { row ->
                    val localUri = row.localUri
                    if (!localUri.isNullOrBlank() &&
                        row.source != com.deniscerri.ytdl.playback.model.PlaybackSource.YOUTUBE.name
                    ) {
                        if (!localMediaUriExists(context, localUri)) return@mapNotNull null
                    }
                    val base = PlaybackItem.fromPlaybackHistory(row)
                    val localPath = localUri?.takeIf { it.startsWith("file://") }?.removePrefix("file://")
                    val deviceMatch = localPath?.let { runCatching { File(it).absolutePath.lowercase() }.getOrNull() }
                        ?.let { deviceByPath[it] }
                    if (deviceMatch != null && base.artist.isNullOrBlank() && !deviceMatch.artist.isNullOrBlank()) {
                        base.copy(
                            title = deviceMatch.title.ifBlank { base.title },
                            artist = deviceMatch.artist,
                            album = base.album ?: deviceMatch.album
                        )
                    } else {
                        base
                    }
                }
                if (items.isNotEmpty()) {
                    PlaybackArtworkLoader.prefetchFirstScreen(
                        context = context,
                        entries = items.take(8).map { it.artworkUri to it.localUri },
                        maxItems = 8,
                    )
                }
                items
            }
        }

        val existingLikedItems by produceState(
            initialValue = likedItems,
            likedItems,
            filePresenceRefreshTick
        ) {
            value = withContext(Dispatchers.IO) {
                likedItems.filter { item ->
                    val localUri = item.localUri
                    if (!localUri.isNullOrBlank() &&
                        item.source != com.deniscerri.ytdl.playback.model.PlaybackSource.YOUTUBE
                    ) {
                        localMediaUriExists(context, localUri)
                    } else {
                        true
                    }
                }
            }
        }

        val dateMsById = remember(downloadHistory, recentHistory) {
            buildMap {
                downloadHistory.forEach { h ->
                    val ms = normalizeEpochMs(h.time).takeIf { it > 0L } ?: h.id
                    put("dl:${h.id}", ms)
                }
                recentHistory.forEach { r ->
                    if (!containsKey(r.mediaId) && r.lastPlayedAt > 0L) {
                        put(r.mediaId, r.lastPlayedAt)
                    }
                }
            }
        }
        val playedAtById = remember(recentHistory) {
            recentHistory.associate { it.mediaId to it.lastPlayedAt }
        }

        val basePlayList = remember(destination, downloadQueue, existingLikedItems, recentQueue) {
            when (destination) {
                PlayDestination.HOME -> downloadQueue
                PlayDestination.LIKED -> existingLikedItems
                PlayDestination.RECENT -> recentQueue
                PlayDestination.DEVICE -> emptyList()
            }
        }
        val sortedBasePlayList = remember(basePlayList, playSort, playDescending, dateMsById, playedAtById) {
            sortPlayItems(basePlayList, playSort, playDescending, dateMsById, playedAtById)
        }

        var hybridPlayItems by remember { mutableStateOf<List<PlaybackItem>?>(null) }
        var hybridPlaySnippets by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

        LaunchedEffect(destination, searchQuery, basePlayList, searchIndexRevision) {
            if (destination == PlayDestination.DEVICE || searchQuery.isBlank()) {
                hybridPlayItems = null
                hybridPlaySnippets = emptyMap()
                return@LaunchedEffect
            }
            delay(120L)
            val res = HybridSearchCoordinator.searchScopedPlayItems(
                context = context,
                scopedItems = basePlayList,
                rawQuery = searchQuery,
            )
            hybridPlayItems = res.items
            hybridPlaySnippets = res.lyricSnippets
        }

        val currentList = if (searchQuery.isBlank()) {
            sortedBasePlayList
        } else {
            hybridPlayItems ?: remember(basePlayList, searchQuery) {
                val q = searchQuery.trim().lowercase()
                basePlayList.filter {
                    it.title.lowercase().contains(q) ||
                        (it.artist?.lowercase()?.contains(q) == true)
                }
            }
        }

        val itemSubtitles = remember(currentList, playFields, dateMsById) {
            currentList.associate { item ->
                val sub = item.playDetailSubtitle(context, playFields, dateMsById[item.mediaId]).orEmpty()
                item.mediaId to sub
            }
        }

        val recentIdSet = remember(recentHistory) {
            if (recentHistory.isEmpty()) emptySet() else recentHistory.mapTo(HashSet(recentHistory.size)) { it.mediaId }
        }
        val currentPlayingId = playbackSummary.currentItem?.mediaId
        val queueIdSet = playbackSummary.queueIds

        val statusFor: (DeviceMedia) -> DevicePlayStatus = remember(currentPlayingId, queueIdSet, recentIdSet) {
            { media ->
                val canonicalId = runCatching { playbackItemFor(media).mediaId }.getOrNull()
                when {
                    currentPlayingId == media.mediaId || (canonicalId != null && currentPlayingId == canonicalId) -> DevicePlayStatus.PLAYING
                    media.mediaId in queueIdSet || (canonicalId != null && canonicalId in queueIdSet) -> DevicePlayStatus.QUEUED
                    media.mediaId in recentIdSet || (canonicalId != null && canonicalId in recentIdSet) -> DevicePlayStatus.PLAYED
                    else -> DevicePlayStatus.NEW
                }
            }
        }

        val sortedDeviceFolders = remember(deviceItems, deviceSort, deviceNewestFirst, playedAtById, statusFor) {
            val rawFolders = groupDeviceFolders(deviceItems)
            sortDeviceFolders(rawFolders, deviceSort, deviceNewestFirst, playedAtById, statusFor).map { folder ->
                folder.copy(items = sortDeviceMedia(folder.items, deviceSort, deviceNewestFirst, playedAtById, statusFor))
            }
        }

        val scopedDeviceBase = remember(deviceItems, selectedFolder) {
            if (selectedFolder != null) {
                deviceItems.filter { it.folderPath == selectedFolder }
            } else {
                deviceItems
            }
        }
        val sortedScopedDeviceBase = remember(scopedDeviceBase, deviceSort, deviceNewestFirst, playedAtById, statusFor) {
            sortDeviceMedia(scopedDeviceBase, deviceSort, deviceNewestFirst, playedAtById, statusFor)
        }

        var hybridDeviceItems by remember { mutableStateOf<List<DeviceMedia>?>(null) }
        var hybridDeviceSnippets by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

        LaunchedEffect(destination, selectedFolder, searchQuery, scopedDeviceBase, searchIndexRevision) {
            if (destination != PlayDestination.DEVICE || searchQuery.isBlank()) {
                hybridDeviceItems = null
                hybridDeviceSnippets = emptyMap()
                return@LaunchedEffect
            }
            delay(120L)
            val res = HybridSearchCoordinator.searchScopedDeviceMedia(
                context = context,
                scopedMedia = scopedDeviceBase,
                rawQuery = searchQuery,
            )
            hybridDeviceItems = res.items
            hybridDeviceSnippets = res.lyricSnippets
        }

        val sortedDeviceMedia = if (searchQuery.isBlank()) {
            sortedScopedDeviceBase
        } else {
            hybridDeviceItems ?: remember(scopedDeviceBase, searchQuery) {
                val q = searchQuery.trim().lowercase()
                scopedDeviceBase.filter {
                    it.title.lowercase().contains(q) ||
                        (it.artist?.lowercase()?.contains(q) == true) ||
                        (it.album?.lowercase()?.contains(q) == true) ||
                        it.folderPath.lowercase().contains(q) ||
                        it.displayName.lowercase().contains(q)
                }
            }
        }

        val deviceSubtitles = remember(deviceItems, deviceFields, playedAtById, statusFor) {
            deviceItems.associate { media ->
                val sub = media.detailParts(
                    context = context,
                    fields = deviceFields,
                    status = statusFor(media),
                    lastPlayedAt = playedAtById[media.mediaId] ?: 0L
                ).joinToString(" · ")
                media.mediaId to sub
            }
        }

        val likedIds = remember(likedItems) {
            likedItems.map { it.mediaId }.toSet()
        }

        PlayScreen(
            destination = destination,
            searchQuery = searchQuery,
            isGrid = if (destination == PlayDestination.DEVICE) {
                deviceLayoutMode == DeviceLayoutMode.GRID
            } else {
                playLayoutMode == DeviceLayoutMode.GRID && destination != PlayDestination.HOME
            },
            deviceShowMode = deviceShowMode,
            deviceShowCarousel = deviceShowCarousel,
            items = currentList,
            itemSubtitles = itemSubtitles,
            itemLyricSnippets = hybridPlaySnippets,
            deviceFolders = sortedDeviceFolders,
            deviceMedia = sortedDeviceMedia,
            deviceSubtitles = deviceSubtitles,
            deviceLyricSnippets = hybridDeviceSnippets,
            selectedFolder = selectedFolder,
            hasDevicePermission = hasDevicePermission,
            nowPlayingItem = playbackSummary.currentItem,
            isPlaying = playbackSummary.playing,
            likedIds = likedIds,
            homeCount = downloadQueue.size,
            likedCount = existingLikedItems.size,
            recentCount = recentQueue.size,
            deviceCount = deviceItems.size,
            onSelectDestination = { newDest ->
                destination = newDest
                searchQuery = ""
                if (newDest == PlayDestination.DEVICE) {
                    selectedFolder = null
                    checkDevicePermissions()
                    if (hasDevicePermission) {
                        loadDeviceMedia(force = deviceItems.isEmpty())
                    }
                }
            },
            onSearchQueryChange = { searchQuery = it },
            onOpenViewOptions = { openViewOptionsSheet() },
            onClearHistory = { clearCurrentDestinationHistory() },
            onTrackClick = { clicked ->
                val playQueue = if (destination == PlayDestination.HOME && clicked.type == PlaybackType.AUDIO) {
                    currentList.filter { it.type == PlaybackType.AUDIO }
                } else {
                    currentList
                }.ifEmpty { listOf(clicked) }
                val index = playQueue.indexOfFirst { it.mediaId == clicked.mediaId }.coerceAtLeast(0)
                PlaybackLauncher.playAll(context, playQueue, index)
            },
            onToggleLike = { item -> LikedStore.toggle(item) },
            onPlayNext = { item ->
                PlaybackController.playNext(item)
                Toast.makeText(context, R.string.play_next, Toast.LENGTH_SHORT).show()
            },
            onAddToQueue = { item ->
                PlaybackController.addToQueue(item)
                Toast.makeText(context, R.string.add_to_queue, Toast.LENGTH_SHORT).show()
            },
            canMoveTrackToVault = { item -> resolveLocalVideoMoveTarget(item) != null },
            onMoveTracksToVault = { selected -> movePlaybackItemsToVault(selected) },
            onDeleteTracks = { selected -> deletePlaybackItems(destination, selected) },
            onDeviceFolderSelect = { folder -> selectedFolder = folder },
            onDeviceMediaClick = { media -> playDeviceMedia(media, sortedDeviceMedia) },
            isDeviceMediaLiked = { media -> playbackItemFor(media).mediaId in likedIds },
            onToggleDeviceLike = { media -> LikedStore.toggle(playbackItemFor(media)) },
            onPlayDeviceNext = { media ->
                PlaybackController.playNext(playbackItemFor(media))
                Toast.makeText(context, R.string.play_next, Toast.LENGTH_SHORT).show()
            },
            onAddDeviceToQueue = { media ->
                PlaybackController.addToQueue(playbackItemFor(media))
                Toast.makeText(context, R.string.add_to_queue, Toast.LENGTH_SHORT).show()
            },
            onMoveDeviceMediaToVault = { selected -> moveDeviceMediaToVault(selected) },
            onDeleteDeviceMedia = { selected -> deleteDeviceMediaItems(selected) },
            onRequestDevicePermission = {
                devicePermissionLauncher.launch(DevicePermissions.required())
            },
            onEnsureBottomBarVisible = {
                (activity as? MainActivity)?.showBottomBarDock()
            }
        )
    }

    private fun localMediaUriExists(context: android.content.Context, localUri: String): Boolean {
        val parsed = runCatching { Uri.parse(localUri) }.getOrNull()
        return when {
            parsed?.scheme == "content" -> runCatching {
                context.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { true } ?: false
            }.getOrDefault(false)
            parsed?.scheme == "file" -> {
                val p = parsed.path
                !p.isNullOrBlank() && FileUtil.exists(p)
            }
            !localUri.contains("://") -> FileUtil.exists(localUri)
            else -> true
        }
    }
}
