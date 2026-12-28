package com.deniscerri.ytdl.cb

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CbInstalledVpnApp(
    val packageName: String,
    val displayName: String,
)

data class CbVpnStatus(
    val isVpnActive: Boolean = false,
    val installedVpns: List<CbInstalledVpnApp> = emptyList(),
)

/**
 * Monitors live Android VPN connectivity (`NetworkCapabilities.TRANSPORT_VPN`) and discovers
 * commonly used privacy VPN apps (Proton VPN, Windscribe, Mullvad, WireGuard, Orbot, etc.)
 * without requiring extra runtime permissions.
 */
class CbVpnGuard(context: Context) {

    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _status = MutableStateFlow(
        CbVpnStatus(
            isVpnActive = isVpnCurrentlyActive(cm),
            installedVpns = discoverInstalledVpns(appContext),
        )
    )
    val status: StateFlow<CbVpnStatus> = _status.asStateFlow()

    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
    }

    fun start() {
        refresh()
        if (registered) return
        val manager = cm ?: return
        runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            manager.registerNetworkCallback(req, callback)
            registered = true
        }
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { cm?.unregisterNetworkCallback(callback) }
    }

    fun refresh() {
        _status.value = CbVpnStatus(
            isVpnActive = isVpnCurrentlyActive(cm),
            installedVpns = discoverInstalledVpns(appContext),
        )
    }

    fun createLaunchIntent(packageName: String): Intent? {
        return runCatching {
            appContext.packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }.getOrNull()
    }

    companion object {
        private val KNOWN_PRIVACY_VPNS = listOf(
            "ch.protonvpn.android" to "Proton VPN",
            "com.windscribe.vpn" to "Windscribe",
            "net.mullvad.mullvadvpn" to "Mullvad VPN",
            "com.wireguard.android" to "WireGuard",
            "org.torproject.android" to "Orbot (Tor)",
            "net.ivpn.client" to "IVPN",
            "com.surfshark.vpnclient.android" to "Surfshark",
            "com.nordvpn.android" to "NordVPN",
            "com.adguard.vpn" to "AdGuard VPN",
        )

        fun isVpnCurrentlyActive(context: Context): Boolean {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            return isVpnCurrentlyActive(cm)
        }

        private fun isVpnCurrentlyActive(cm: ConnectivityManager?): Boolean {
            if (cm == null) return false
            return runCatching {
                // Prefer activeNetwork check first (verifies VPN transport + internet routing
                // rather than accepting local-only non-routing VPN stubs).
                val active = cm.activeNetwork
                val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
                if (activeCaps != null &&
                    activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ) {
                    return@runCatching true
                }
                @Suppress("DEPRECATION")
                val networks = cm.allNetworks
                networks.any { net ->
                    val caps = cm.getNetworkCapabilities(net)
                    caps != null &&
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                }
            }.getOrDefault(false)
        }

        fun discoverInstalledVpns(context: Context): List<CbInstalledVpnApp> {
            val pm = context.packageManager
            return KNOWN_PRIVACY_VPNS.mapNotNull { (pkg, fallbackName) ->
                runCatching {
                    val appInfo = pm.getApplicationInfo(pkg, 0)
                    val label = pm.getApplicationLabel(appInfo).toString().takeIf { it.isNotBlank() }
                        ?: fallbackName
                    if (pm.getLaunchIntentForPackage(pkg) != null) {
                        CbInstalledVpnApp(packageName = pkg, displayName = label)
                    } else null
                }.getOrNull()
            }
        }
    }
}
