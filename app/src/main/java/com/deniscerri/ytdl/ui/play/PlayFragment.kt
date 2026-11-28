package com.deniscerri.ytdl.ui.play

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
            refreshPlayPreferences()
        }
        parentFragmentManager.setFragmentResultListener(
            MediaViewOptionsSheet.REQUEST_DEVICE,
            viewLifecycleOwner
        ) { _, _ ->
            if (refreshDevicePreferences()) {
                loadDeviceMedia(force = true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isAdded) return
        (activity as? MainActivity)?.showBottomNavigation()
        checkDevicePermissions()
        refreshPlayPreferences()
        val devicePrefsChanged = refreshDevicePreferences()
        if (hasDevicePermission && (deviceItems.isEmpty() || devicePrefsChanged)) {
            loadDeviceMedia(force = devicePrefsChanged)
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

            val appContext = context.applicationContext
            launch(Dispatchers.IO) {
                val semaphore = Semaphore(3)
                coroutineScope {
                    loaded.map { media ->
                        val uri = media.filePath ?: media.contentUri.toString()
                        async {
                            semaphore.withPermit {
                                runCatching {
                                    PlaybackArtworkLoader.loadUriBitmap(appContext, uri, fullQuality = false)
                                }
                            }
                        }
                    }.awaitAll()
                }
            }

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
                        if (dlId != null) {
                            db.historyDao.delete(dlId)
                        }
                        db.playbackHistoryDao.delete(item.mediaId)
                        LikedStore.remove(item.mediaId)
                    }
                    PlaybackController.removeByMediaIdsOrPaths(removedIds, removedPaths)
                }
                PlayDestination.DEVICE -> Unit
            }
            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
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
            if (removedIds.isNotEmpty() || removedPaths.isNotEmpty()) {
                PlaybackController.removeByMediaIdsOrPaths(removedIds, removedPaths)
            }
            withContext(Dispatchers.Main) {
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
                if (deletedCount > 0) loadDeviceMedia(force = true)
            }
        }
    }

    @Composable
    override fun Content() {
        val context = requireContext()
        val db = remember { DBManager.getInstance(context) }
        val playbackState by PlaybackController.state.collectAsState()
        val likedItems by LikedStore.items.collectAsState()

        val recentHistory by remember { db.playbackHistoryDao.getRecent(100) }
            .collectAsState(initial = emptyList())
        val downloadHistory by remember { db.historyDao.getAllHistory() }
            .collectAsState(initial = emptyList())

        val deviceByPath = remember(deviceItems) {
            deviceItems.mapNotNull { media ->
                media.filePath?.let { File(it).absolutePath.lowercase() to media }
            }.toMap()
        }

        val downloadQueue = remember(downloadHistory, deviceByPath) {
            val filtered = downloadHistory
                .filter { it.type == DownloadType.audio || it.type == DownloadType.video }
                .filter { it.downloadPath.isNotEmpty() }
                .distinctBy { it.url }
                .take(200)
            historyByPath = filtered.associateBy { item ->
                val p = item.downloadPath.firstOrNull().orEmpty()
                if (p.isNotEmpty()) File(p).absolutePath.lowercase() else ""
            }.filterKeys { it.isNotEmpty() }
            downloadItemsById = filtered.associateBy { it.id }
            filtered.map { history ->
                val base = PlaybackItem.fromHistory(history)
                val path = history.downloadPath.firstOrNull()?.let { p ->
                    runCatching { File(p).absolutePath.lowercase() }.getOrNull()
                }
                val deviceMatch = path?.let { deviceByPath[it] }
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
            }
        }

        val recentQueue = remember(recentHistory, deviceByPath) {
            recentHistory.map { row ->
                val base = PlaybackItem.fromPlaybackHistory(row)
                val localPath = row.localUri?.takeIf { it.startsWith("file://") }?.removePrefix("file://")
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
        }

        LaunchedEffect(downloadQueue, likedItems, recentQueue) {
            val localUris = (downloadQueue + likedItems + recentQueue)
                .mapNotNull { it.localUri?.takeIf(String::isNotBlank) }
                .distinct()
            if (localUris.isEmpty()) return@LaunchedEffect
            val appContext = context.applicationContext
            withContext(Dispatchers.IO) {
                val semaphore = Semaphore(3)
                coroutineScope {
                    localUris.map { uri ->
                        async {
                            semaphore.withPermit {
                                runCatching {
                                    PlaybackArtworkLoader.loadUriBitmap(appContext, uri, fullQuality = false)
                                }
                            }
                        }
                    }.awaitAll()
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

        val currentList = remember(
            destination, downloadQueue, likedItems, recentQueue, searchQuery,
            playSort, playDescending, dateMsById, playedAtById
        ) {
            val base = when (destination) {
                PlayDestination.HOME -> downloadQueue
                PlayDestination.LIKED -> likedItems
                PlayDestination.RECENT -> recentQueue
                PlayDestination.DEVICE -> emptyList()
            }
            val filtered = if (searchQuery.isBlank()) {
                base
            } else {
                val q = searchQuery.trim().lowercase()
                base.filter {
                    it.title.lowercase().contains(q) ||
                        (it.artist?.lowercase()?.contains(q) == true)
                }
            }
            sortPlayItems(filtered, playSort, playDescending, dateMsById, playedAtById)
        }

        val itemSubtitles = remember(currentList, playFields, dateMsById) {
            currentList.associate { item ->
                val sub = item.playDetailSubtitle(context, playFields, dateMsById[item.mediaId]).orEmpty()
                item.mediaId to sub
            }
        }

        val statusFor: (DeviceMedia) -> DevicePlayStatus = remember(playbackState, recentHistory) {
            { media ->
                val currentId = playbackState.currentItem?.mediaId
                val canonicalId = runCatching { playbackItemFor(media).mediaId }.getOrNull()
                when {
                    currentId == media.mediaId || (canonicalId != null && currentId == canonicalId) -> DevicePlayStatus.PLAYING
                    playbackState.queue.any { it.mediaId == media.mediaId || (canonicalId != null && it.mediaId == canonicalId) } -> DevicePlayStatus.QUEUED
                    recentHistory.any { it.mediaId == media.mediaId || (canonicalId != null && it.mediaId == canonicalId) } -> DevicePlayStatus.PLAYED
                    else -> DevicePlayStatus.NEW
                }
            }
        }

        val sortedDeviceFolders = remember(deviceItems, deviceSort, deviceNewestFirst, playedAtById, playbackState) {
            val rawFolders = groupDeviceFolders(deviceItems)
            sortDeviceFolders(rawFolders, deviceSort, deviceNewestFirst, playedAtById, statusFor).map { folder ->
                folder.copy(items = sortDeviceMedia(folder.items, deviceSort, deviceNewestFirst, playedAtById, statusFor))
            }
        }

        val sortedDeviceMedia = remember(
            deviceItems, selectedFolder, searchQuery, deviceSort, deviceNewestFirst, playedAtById, playbackState
        ) {
            val scoped = if (selectedFolder != null) {
                deviceItems.filter { it.folderPath == selectedFolder }
            } else {
                deviceItems
            }
            val filtered = if (searchQuery.isBlank()) {
                scoped
            } else {
                val q = searchQuery.trim().lowercase()
                scoped.filter {
                    it.title.lowercase().contains(q) ||
                        (it.artist?.lowercase()?.contains(q) == true) ||
                        (it.album?.lowercase()?.contains(q) == true) ||
                        it.folderPath.lowercase().contains(q) ||
                        it.displayName.lowercase().contains(q)
                }
            }
            sortDeviceMedia(filtered, deviceSort, deviceNewestFirst, playedAtById, statusFor)
        }

        val deviceSubtitles = remember(deviceItems, deviceFields, recentHistory, playbackState) {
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
            deviceFolders = sortedDeviceFolders,
            deviceMedia = sortedDeviceMedia,
            deviceSubtitles = deviceSubtitles,
            selectedFolder = selectedFolder,
            hasDevicePermission = hasDevicePermission,
            nowPlayingItem = playbackState.currentItem,
            isPlaying = playbackState.playing,
            likedIds = likedIds,
            homeCount = downloadQueue.size,
            likedCount = likedItems.size,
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
            }
        )
    }
}
