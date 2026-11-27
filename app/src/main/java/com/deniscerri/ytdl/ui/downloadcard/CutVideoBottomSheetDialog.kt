package com.deniscerri.ytdl.ui.downloadcard

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.ViewModelProvider
import com.deniscerri.ytdl.database.models.ChapterItem
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.ui.compose.downloadcard.CutVideoSheet
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Top-level alias kept for callers that imported the listener directly before the
 * Compose migration (UiUtil.configureVideo / DownloadConfigSheet).
 */
typealias VideoCutListener = CutVideoBottomSheetDialog.VideoCutListener

/**
 * CutVideoBottomSheetDialog migrated to Jetpack Compose (eleXML §5 A19).
 * Restores streaming media extraction + chapter loading via [ResultViewModel.getStreamingUrlAndChapters].
 */
class CutVideoBottomSheetDialog(
    private val _item: DownloadItem? = null,
    private val _listener: VideoCutListener? = null
) : BottomSheetDialogFragment() {

    interface VideoCutListener {
        fun onSaveCut(cutStart: String, cutEnd: String, mergeCuts: Boolean)
        fun onSaveSections(sections: String, mergeCuts: Boolean) {
            val parts = sections.split(";").firstOrNull()?.split("-").orEmpty()
            onSaveCut(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }, mergeCuts)
        }
        fun onClearCut()
    }

    private var item: DownloadItem? = _item
    private var listener: VideoCutListener? = _listener
    private lateinit var resultViewModel: ResultViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resultViewModel = ViewModelProvider(this)[ResultViewModel::class.java]
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val currentItem = item ?: return ComposeView(requireContext())

        val cutPair = if (currentItem.downloadSections.startsWith("*")) {
            val cleaned = currentItem.downloadSections.removePrefix("*")
            val parts = cleaned.split("-")
            Pair(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" })
        } else {
            Pair("", "")
        }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                YtdlnisTheme {
                    val prefs = remember { androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext()) }
                    var streamUrls by remember { mutableStateOf<List<String>>(emptyList()) }
                    var chapters by remember { mutableStateOf<List<ChapterItem>>(emptyList()) }
                    var isStreamLoading by remember { mutableStateOf(currentItem.url.isNotBlank()) }

                    LaunchedEffect(currentItem.url) {
                        if (currentItem.url.isNotBlank()) {
                            isStreamLoading = true
                            val data = withContext(Dispatchers.IO) {
                                runCatching { resultViewModel.getStreamingUrlAndChapters(currentItem.url) }.getOrNull()
                            }
                            if (data != null) {
                                streamUrls = data.first.filter { it.isNotBlank() }
                                chapters = data.second.orEmpty()
                            }
                            isStreamLoading = false
                        }
                    }

                    CutVideoSheet(
                        videoUrl = streamUrls.firstOrNull().orEmpty(),
                        thumbUrl = currentItem.thumb,
                        durationStr = currentItem.duration,
                        initialSections = currentItem.downloadSections,
                        streamUrls = streamUrls,
                        isStreamLoading = isStreamLoading,
                        initialStart = cutPair.first,
                        initialEnd = cutPair.second,
                        chapters = chapters,
                        initialMergeCuts = currentItem.mergeCuts,
                        initialForceKeyframes = prefs.getBoolean("force_keyframes", false),
                        onForceKeyframesChanged = { enabled ->
                            prefs.edit().putBoolean("force_keyframes", enabled).apply()
                        },
                        onConfirm = { start, end, mergeCuts ->
                            if (start.isBlank() && end.isBlank()) {
                                listener?.onClearCut()
                            } else {
                                listener?.onSaveCut(start, end, mergeCuts)
                            }
                            dismiss()
                        },
                        onConfirmSections = { sections, mergeCuts ->
                            if (sections.isBlank()) {
                                listener?.onClearCut()
                            } else {
                                listener?.onSaveSections(sections, mergeCuts)
                            }
                            dismiss()
                        },
                        onDismiss = { dismiss() }
                    )
                }
            }
        }
    }
}
