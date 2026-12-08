package com.deniscerri.ytdl.ui.compose.settings

import androidx.annotation.StringRes
import com.deniscerri.ytdl.R

enum class SettingsRoute(
    val bentoId: String? = null,
    @param:StringRes val titleRes: Int,
) {
    MAIN(null, R.string.settings),
    DOWNLOADS("downloads", R.string.downloads),
    OBSERVE_SOURCES(null, R.string.observe_sources),
    APPEARANCE("look_and_feel", R.string.look_and_feel),
    PLAYER("player", R.string.player),
    FOLDERS("folders", R.string.directories),
    TEMPORARY_FILES(null, R.string.temporary_files),
    GENERAL("general", R.string.general),
    PROCESSING("processing", R.string.processing),
    UPDATING("updating", R.string.updating),
    APP_UPDATE(null, R.string.update_app),
    CHANGELOG(null, R.string.changelog),
    YTDLP_UPDATE(null, R.string.update_ytdl),
    PACKAGES(null, R.string.packages),
    ADVANCED("advanced", R.string.advanced),
    PLAYER_CLIENTS(null, R.string.player_client),
    GENERATE_PO_TOKENS(null, R.string.generate_potokens),
    BACKUP_RESTORE("backup_restore", R.string.backup_restore),
    ABOUT("about", R.string.about);

    companion object {
        fun fromDestinationId(destId: Int): SettingsRoute = when (destId) {
            R.id.appearanceSettingsFragment -> APPEARANCE
            R.id.generalSettingsFragment -> GENERAL
            R.id.playerSettingsFragment -> PLAYER
            R.id.folderSettingsFragment -> FOLDERS
            R.id.temporaryFilesFragment -> TEMPORARY_FILES
            R.id.downloadSettingsFragment -> DOWNLOADS
            R.id.observeSourcesFragment -> OBSERVE_SOURCES
            R.id.processingSettingsFragment -> PROCESSING
            R.id.updateSettingsFragment -> UPDATING
            R.id.appUpdateSettingsFragment -> APP_UPDATE
            R.id.changeLogFragment -> CHANGELOG
            R.id.ytdlpUpdateSettingsFragment -> YTDLP_UPDATE
            R.id.packagesFragment -> PACKAGES
            R.id.advancedSettingsFragment -> ADVANCED
            R.id.youtubePlayerClientFragment -> PLAYER_CLIENTS
            R.id.generateYoutubePoTokensFragment -> GENERATE_PO_TOKENS
            R.id.backupSettingsFragment -> BACKUP_RESTORE
            R.id.aboutSettingsFragment -> ABOUT
            else -> MAIN
        }
    }
}
