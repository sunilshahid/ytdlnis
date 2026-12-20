package com.deniscerri.ytdl.ui.compose.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.ConfirmDialog
import com.deniscerri.ytdl.util.ObserveNetworkGuard
import com.deniscerri.ytdl.util.ObserveNetworkMode
import com.deniscerri.ytdl.vault.VaultRepository

/**
 * Material 3 Expressive segmented settings screen for Observe Sources:
 * - Default network constraints & Trusted Home Wi-Fi (SSID + BSSID) matching
 * - Android 9+ Location permission & toggle guidance + Any Unmetered Wi-Fi fallback
 * - Default check interval, download type, Private Vault target, cookies & flat-playlist options
 * - YouTube Watch Later cookie readiness & synced video ID cache management
 */
@Composable
fun ObserveSourcesSettingsScreen(
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var refreshTick by remember { mutableIntStateOf(0) }
    var showClearWatchLaterDialog by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var networkMode by remember(refreshTick) {
        mutableStateOf(ObserveNetworkGuard.getDefaultNetworkMode(context))
    }
    var savedSsid by remember(refreshTick) {
        mutableStateOf(ObserveNetworkGuard.getHomeWifiSsid(context))
    }
    var savedBssid by remember(refreshTick) {
        mutableStateOf(ObserveNetworkGuard.getHomeWifiBssid(context))
    }
    val wifiSnap = remember(refreshTick) { ObserveNetworkGuard.readCurrentWifi(context) }
    val cookiesReady = remember(refreshTick) { ObserveNetworkGuard.hasCookiesConfigured(context) }
    val vaultInitialized = remember(refreshTick) {
        runCatching { VaultRepository.isInitialized(context) }.getOrDefault(false)
    }
    val vaultStealthEnabled = remember(refreshTick) {
        runCatching { VaultRepository.isStealthEnabled(context) }.getOrDefault(false)
    }
    var watchLaterCount by remember(refreshTick) {
        mutableIntStateOf(ObserveNetworkGuard.getWatchLaterSyncedCount(context))
    }

    fun captureCurrentWifi() {
        ObserveNetworkGuard.saveCurrentHomeWifi(context)
            .onSuccess { (ssid, bssid) ->
                savedSsid = ssid
                savedBssid = bssid
                networkMode = ObserveNetworkMode.HOME_WIFI
                ObserveNetworkGuard.reconcilePendingObserveWork(context)
                refreshTick++
                val detail = if (bssid.isNotBlank()) "$ssid ($bssid)" else ssid
                Toast.makeText(context, "Home Wi-Fi saved: $detail", Toast.LENGTH_SHORT).show()
            }
            .onFailure { err ->
                Toast.makeText(context, err.message ?: "Could not read Wi-Fi", Toast.LENGTH_LONG).show()
            }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && result[Manifest.permission.ACCESS_COARSE_LOCATION] == true)
        refreshTick++
        if (granted) {
            if (ObserveNetworkGuard.isLocationEnabled(context)) {
                captureCurrentWifi()
            } else {
                Toast.makeText(
                    context,
                    "Turn ON device Location so Android can read your Wi-Fi name",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            Toast.makeText(
                context,
                "Location permission is needed on Android 9+ to read Wi-Fi SSID",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshTick++
    }

    val networkModeEntries = remember { ObserveNetworkMode.entries.map { it.label } }
    val networkModeValues = remember { ObserveNetworkMode.entries.map { it.prefValue } }

    val intervalEntries = remember {
        listOf("Every 1 hour", "Every 2 hours", "Every 3 hours", "Every 6 hours", "Every 12 hours", "Daily")
    }
    val intervalValues = remember { listOf("1", "2", "3", "6", "12", "24") }

    val downloadTypeEntries = remember(context) {
        listOf(
            context.getString(R.string.video),
            context.getString(R.string.audio),
            "CMD",
        )
    }
    val downloadTypeValues = remember { listOf("video", "audio", "command") }

    SettingsScreenColumn(modifier = modifier) {
        // Section 1: Network & Trusted Wi-Fi
        SettingsGroup(title = "Network & Trusted Wi-Fi") {
            SettingsListPreference(
                title = "Default sync network",
                dialogTitle = "Default sync network",
                key = ObserveNetworkGuard.KEY_NETWORK_MODE,
                defaultValue = ObserveNetworkMode.UNMETERED_WIFI.prefValue,
                entries = networkModeEntries,
                entryValues = networkModeValues,
                value = networkMode.prefValue,
                iconRes = R.drawable.metered_networks,
                onValueChange = { newVal ->
                    networkMode = ObserveNetworkMode.fromPref(newVal)
                    ObserveNetworkGuard.reconcilePendingObserveWork(context)
                    refreshTick++
                },
            )

            // Saved Home Wi-Fi status + clear button
            val savedWifiSummary = when {
                savedSsid.isNotBlank() && savedBssid.isNotBlank() -> "$savedSsid · $savedBssid"
                savedSsid.isNotBlank() -> savedSsid
                else -> "Not set · tap 'Use Current Wi-Fi' while connected at home"
            }
            SettingsPreference(
                title = "Saved Home Wi-Fi",
                summary = savedWifiSummary,
                iconRes = R.drawable.baseline_network_locked_24,
                trailing = if (savedSsid.isNotBlank() || savedBssid.isNotBlank()) {
                    {
                        IconButton(
                            onClick = {
                                ObserveNetworkGuard.clearSavedHomeWifi(context)
                                ObserveNetworkGuard.reconcilePendingObserveWork(context)
                                savedSsid = ""
                                savedBssid = ""
                                refreshTick++
                                Toast.makeText(context, "Saved Home Wi-Fi cleared", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_delete_all),
                                contentDescription = stringResource(R.string.clear),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                } else null,
            )

            // One-tap "Use Current Wi-Fi" button
            val currentWifiHint = when {
                !wifiSnap.isWifiConnected -> "Not connected to Wi-Fi right now"
                !wifiSnap.locationPermissionGranted -> "Tap to grant Location permission & save SSID + BSSID"
                !wifiSnap.locationEnabled -> "Location is OFF · tap to open Location settings"
                !wifiSnap.ssid.isNullOrBlank() -> "Connected: ${wifiSnap.ssid} · tap to save as Home Wi-Fi"
                else -> "Connected to Wi-Fi · tap to capture SSID & BSSID"
            }
            SettingsPreference(
                title = "Use Current Wi-Fi",
                summary = currentWifiHint,
                iconRes = R.drawable.ic_check,
                showChevron = true,
                onClick = {
                    when {
                        !wifiSnap.isWifiConnected -> {
                            Toast.makeText(context, "Connect to your Home Wi-Fi first", Toast.LENGTH_SHORT).show()
                        }
                        !wifiSnap.locationPermissionGranted -> {
                            locationPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                )
                            )
                        }
                        !wifiSnap.locationEnabled -> {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                            }
                        }
                        else -> captureCurrentWifi()
                    }
                },
            )

            // Android 9+ Location diagnostic banner row when Specific Home Wi-Fi is active
            if (networkMode == ObserveNetworkMode.HOME_WIFI) {
                val needsPerm = !wifiSnap.locationPermissionGranted
                val needsToggle = !wifiSnap.locationEnabled
                val needsBg = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !wifiSnap.backgroundLocationGranted
                if (needsPerm || needsToggle || needsBg) {
                    val diagSummary = when {
                        needsPerm -> "Android 9+ requires Location permission to read Wi-Fi SSID. Tap to grant."
                        needsToggle -> "Android 9+ returns <unknown ssid> when Location is OFF. Tap to enable Location."
                        else -> "Android 10+ requires 'Allow all the time' Location for background Wi-Fi checks. Tap to grant."
                    }
                    SettingsPreference(
                        title = "Wi-Fi SSID Location check",
                        summary = diagSummary,
                        iconRes = R.drawable.ic_info,
                        showChevron = true,
                        onClick = {
                            when {
                                needsPerm -> locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                    )
                                )
                                needsToggle -> runCatching {
                                    context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                                }
                                needsBg && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                                }
                            }
                        },
                    )
                }
            }

            // Fallback to Any Unmetered Wi-Fi toggle
            SettingsSwitchPreference(
                title = "Fallback to Any Unmetered Wi-Fi",
                summary = "Sync on any unmetered Wi-Fi if Location is off or SSID cannot be read",
                key = ObserveNetworkGuard.KEY_FALLBACK_ANY_UNMETERED,
                defaultValue = false,
                iconRes = R.drawable.metered_networks,
                onCheckedChange = { ObserveNetworkGuard.reconcilePendingObserveWork(context) },
            )

            // Require battery not low
            SettingsSwitchPreference(
                title = "Pause when battery is low",
                summary = "Wait for normal battery level before running background Observe checks",
                key = ObserveNetworkGuard.KEY_REQUIRES_BATTERY_NOT_LOW,
                defaultValue = true,
                showDivider = false,
                iconRes = R.drawable.ic_battery,
                onCheckedChange = { ObserveNetworkGuard.reconcilePendingObserveWork(context) },
            )
        }

        Spacer(Modifier.height(6.dp))

        // Section 2: Default Fetching & Target
        SettingsGroup(title = "Default Fetching & Target") {
            SettingsListPreference(
                title = "Default check interval",
                dialogTitle = "Default check interval",
                key = ObserveNetworkGuard.KEY_DEFAULT_INTERVAL_HOURS,
                defaultValue = "2",
                entries = intervalEntries,
                entryValues = intervalValues,
                iconRes = R.drawable.ic_clock,
            )

            SettingsListPreference(
                title = "Default download type",
                dialogTitle = "Default download type",
                key = ObserveNetworkGuard.KEY_DEFAULT_DOWNLOAD_TYPE,
                defaultValue = "video",
                entries = downloadTypeEntries,
                entryValues = downloadTypeValues,
                iconRes = R.drawable.ic_download_type,
            )

            if (!vaultStealthEnabled) {
                SettingsSwitchPreference(
                    title = "Default target: Private Vault",
                    summary = if (vaultInitialized) {
                        "Send new video Observe Sources straight to your Private Vault queue"
                    } else {
                        "Set up Private Vault in More → Vault first"
                    },
                    key = ObserveNetworkGuard.KEY_DEFAULT_VAULT_TARGET,
                    defaultValue = false,
                    enabled = vaultInitialized,
                    iconRes = R.drawable.ic_lock,
                )
            }

            SettingsSwitchPreference(
                title = "Lightweight playlist scan",
                summary = "Always pass --flat-playlist to fetch video IDs using only a few KB",
                key = ObserveNetworkGuard.KEY_FLAT_PLAYLIST,
                defaultValue = true,
                iconRes = R.drawable.ic_speed,
            )

            SettingsSwitchPreference(
                title = "Use cookies for Observe checks",
                summary = "Attach your YouTube cookies during Watch Later & playlist checks",
                key = ObserveNetworkGuard.KEY_USE_COOKIES,
                defaultValue = true,
                iconRes = R.drawable.baseline_cookie_24,
            )

            SettingsSwitchPreference(
                title = "Default 'Only new uploads'",
                summary = "Skip existing backlog on first scan for newly created sources",
                key = ObserveNetworkGuard.KEY_DEFAULT_ONLY_NEW,
                defaultValue = true,
                showDivider = false,
                iconRes = R.drawable.baseline_loop_24,
            )
        }

        Spacer(Modifier.height(6.dp))

        // Section 3: YouTube Watch Later
        SettingsGroup(title = "YouTube Watch Later") {
            SettingsPreference(
                title = "YouTube cookies status",
                summary = if (cookiesReady) {
                    "Cookies ready · Watch Later auto-sync can authenticate"
                } else {
                    "No cookies found · Sign in or import cookies in More → Cookies first"
                },
                iconRes = R.drawable.baseline_cookie_24,
            )

            SettingsPreference(
                title = "Synced Watch Later history",
                summary = if (watchLaterCount == 0) {
                    "No synced Watch Later video IDs recorded yet"
                } else {
                    "$watchLaterCount videos tracked · already-watched & deleted items won't re-download"
                },
                iconRes = R.drawable.baseline_archive_24,
                showDivider = false,
                enabled = watchLaterCount > 0,
                onClick = { showClearWatchLaterDialog = true },
            )
        }

        // Reset Observe Settings
        ResetPreferencesPreference(
            onReset = {
                onReset()
                ObserveNetworkGuard.reconcilePendingObserveWork(context)
                refreshTick++
            }
        )
    }

    if (showClearWatchLaterDialog) {
        ConfirmDialog(
            title = "Clear Watch Later sync history?",
            message = "This clears the $watchLaterCount tracked Watch Later video IDs so videos still in your Watch Later playlist may be downloaded again on the next check.",
            onConfirm = {
                ObserveNetworkGuard.clearWatchLaterSyncedIds(context)
                watchLaterCount = 0
                showClearWatchLaterDialog = false
                Toast.makeText(context, "Watch Later sync history cleared", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showClearWatchLaterDialog = false },
        )
    }
}
