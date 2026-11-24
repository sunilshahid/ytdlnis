package com.deniscerri.ytdl.ui.more.settings.backup

import android.annotation.SuppressLint
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.viewmodel.SettingsViewModel
import com.deniscerri.ytdl.ui.compose.host.ComposeFragment
import com.deniscerri.ytdl.ui.compose.settings.BackupSettingsScreen
import com.deniscerri.ytdl.ui.more.settings.SettingsActivity
import com.deniscerri.ytdl.util.BackupSettingsUtil
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.ThemeUtil
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BackupSettingsFragment : ComposeFragment() {

    private lateinit var settingsViewModel: SettingsViewModel
    private lateinit var preferences: SharedPreferences
    private lateinit var editor: SharedPreferences.Editor

    private var backupPath by mutableStateOf("")
    private var automaticBackup by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsViewModel = ViewModelProvider(this)[SettingsViewModel::class.java]
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        editor = preferences.edit()
        updateState()
    }

    override fun onResume() {
        super.onResume()
        updateState()
        (activity as? SettingsActivity)?.changeTopAppbarTitle(getString(R.string.backup_restore))
    }

    private fun updateState() {
        if (!isAdded) return
        backupPath = FileUtil.formatPath(FileUtil.getBackupPath(requireContext()))
        automaticBackup = preferences.getBoolean("automatic_backup", true)
    }

    @Composable
    override fun Content() {
        BackupSettingsScreen(
            backupPath = backupPath,
            automaticBackup = automaticBackup,
            onBackupClick = { showBackupDialog() },
            onRestoreClick = {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    addFlags(
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    )
                }
                appRestoreResultLauncher.launch(intent)
            },
            onAutomaticBackupToggle = { enabled ->
                editor.putBoolean("automatic_backup", enabled).apply()
                automaticBackup = enabled
            },
            onBackupPathClick = {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    )
                }
                backupPathResultLauncher.launch(intent)
            }
        )
    }

    private fun showBackupDialog() {
        val builder = MaterialAlertDialogBuilder(requireContext())
        builder.setTitle(getString(R.string.select_backup_categories))
        val values = resources.getStringArray(R.array.backup_category_values)
        val entries = resources.getStringArray(R.array.backup_category_entries)
        val checkedItems = BooleanArray(values.size) { true }

        builder.setMultiChoiceItems(entries, checkedItems) { _, which, isChecked ->
            checkedItems[which] = isChecked
        }

        builder.setPositiveButton(getString(R.string.ok)) { _: DialogInterface?, _: Int ->
            lifecycleScope.launch {
                if (checkedItems.none { it }) {
                    view?.let {
                        Snackbar.make(it, R.string.select_backup_categories, Snackbar.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                val selectedItems = values.filterIndexed { index, _ -> checkedItems[index] }
                val pathResult = withContext(Dispatchers.IO) {
                    settingsViewModel.backup(selectedItems)
                }

                if (pathResult.isFailure) {
                    val errorMessage = pathResult.exceptionOrNull()?.message ?: getString(R.string.errored)
                    view?.let { v ->
                        val snack = Snackbar.make(v, errorMessage, Snackbar.LENGTH_LONG)
                        val snackbarView: View = snack.view
                        val snackTextView = snackbarView.findViewById<View>(com.google.android.material.R.id.snackbar_text) as? TextView
                        snackTextView?.maxLines = 9999999
                        snack.setAction(android.R.string.copy) {
                            UiUtil.copyToClipboard(errorMessage, requireActivity())
                        }
                        snack.show()
                    }
                } else {
                    view?.let { v ->
                        val s = Snackbar.make(
                            v,
                            getString(R.string.backup_created_successfully),
                            Snackbar.LENGTH_LONG
                        )
                        s.setAction(R.string.Open_File) {
                            FileUtil.openFileIntent(requireActivity(), pathResult.getOrNull()!!)
                        }
                        s.show()
                    }
                }
            }
        }

        builder.setNegativeButton(getString(R.string.cancel)) { _: DialogInterface?, _: Int -> }
        builder.create().show()
    }

    private var backupPathResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let {
                activity?.contentResolver?.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }

            val path = result.data?.data?.toString().orEmpty()
            backupPath = FileUtil.formatPath(path)
            editor.putString("backup_path", path).apply()
        }
    }

    private var appRestoreResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let {
                activity?.contentResolver?.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            lifecycleScope.launch {
                runCatching {
                    val (restoreData, summary) = BackupSettingsUtil.parse(requireContext(), result.data!!.data!!)
                    val parsedDataMessage = StringBuilder(summary)

                    showAppRestoreInfoDialog(
                        onMerge = {
                            lifecycleScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    settingsViewModel.restoreData(restoreData, requireContext())
                                }
                                if (res) {
                                    showRestoreFinishedDialog(parsedDataMessage.toString())
                                } else {
                                    throw Error()
                                }
                            }
                        },
                        onReset = {
                            lifecycleScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    settingsViewModel.restoreData(restoreData, requireContext(), true)
                                }
                                if (res) {
                                    showRestoreFinishedDialog(parsedDataMessage.toString())
                                } else {
                                    throw Error()
                                }
                            }
                        }
                    )
                }.onFailure {
                    it.printStackTrace()
                    view?.let { v ->
                        Snackbar.make(v, it.message.toString(), Snackbar.LENGTH_INDEFINITE).show()
                    }
                }
            }
        }
    }

    @SuppressLint("RestrictedApi")
    private fun showAppRestoreInfoDialog(onMerge: () -> Unit, onReset: () -> Unit) {
        val builder = MaterialAlertDialogBuilder(requireContext())
        builder.setTitle(getString(R.string.restore))
        builder.setMessage(getString(R.string.restore_info))

        builder.setNegativeButton(getString(R.string.cancel)) { dialog: DialogInterface?, _: Int ->
            dialog?.dismiss()
        }

        builder.setPositiveButton(getString(R.string.restore)) { dialog: DialogInterface?, _: Int ->
            onMerge()
            dialog?.dismiss()
        }

        builder.setNeutralButton(getString(R.string.reset)) { dialog: DialogInterface?, _: Int ->
            onReset()
            dialog?.dismiss()
        }

        val dialog = builder.create()
        dialog.show()
    }

    private fun showRestoreFinishedDialog(message: String) {
        val builder = MaterialAlertDialogBuilder(requireContext())
        builder.setTitle(getString(R.string.restore_complete))
        builder.setMessage(message)

        builder.setPositiveButton(getString(R.string.ok)) { dialog: DialogInterface?, _: Int ->
            dialog?.dismiss()
            ThemeUtil.restartApp(requireActivity())
        }

        val dialog = builder.create()
        dialog.show()

        val textView = dialog.findViewById<TextView>(android.R.id.message)
        textView?.gravity = Gravity.CENTER
    }
}
