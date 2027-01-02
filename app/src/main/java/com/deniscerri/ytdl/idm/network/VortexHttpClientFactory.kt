package com.deniscerri.ytdl.idm.network

import android.annotation.SuppressLint
import android.content.Context
import androidx.preference.PreferenceManager
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Factory for Vortex OkHttp clients enforcing strict security & zero-disk guarantees:
 * - **Explicit `.cache(null)`** on every client (zero HTTP disk caching — critical for Private Vault).
 * - **Manual redirects only** (`followRedirects(false)`, `followSslRedirects(false)`) so every hop
 *   runs through [VortexHeaderSanitizer.executeWithSafeRedirects].
 * - Respects user preferences: `force_ipv4`, `proxy`, `no_check_certificates`, `socket_timeout`.
 * - Supports isolated per-worker `ConnectionPool` + HTTP/1.1 clients for multi-connection HTTP
 *   Range transfers (preventing HTTP/2 single-TCP multiplexing bottlenecks, with H2 fallback).
 */
object VortexHttpClientFactory {

    data class NetworkPrefs(
        val forceIpv4: Boolean = false,
        val proxySpec: String = "",
        val noCheckCertificates: Boolean = false,
        val socketTimeoutSec: Long = 20L,
    )

    fun readNetworkPrefs(context: Context): NetworkPrefs {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        val timeout = prefs.getString("socket_timeout", "20")
            ?.trim()
            ?.toDoubleOrNull()
            ?.toLong()
            ?.coerceIn(5L, 120L)
            ?: 20L
        return NetworkPrefs(
            forceIpv4 = prefs.getBoolean("force_ipv4", false),
            proxySpec = prefs.getString("proxy", "").orEmpty().trim(),
            noCheckCertificates = prefs.getBoolean("no_check_certificates", false),
            socketTimeoutSec = timeout,
        )
    }

    fun createBaseClient(context: Context): OkHttpClient =
        createBaseClient(readNetworkPrefs(context))

    fun createBaseClient(prefs: NetworkPrefs): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .connectTimeout(prefs.socketTimeoutSec.coerceAtMost(30L), TimeUnit.SECONDS)
            .readTimeout(prefs.socketTimeoutSec.coerceAtLeast(15L), TimeUnit.SECONDS)
            .writeTimeout(prefs.socketTimeoutSec.coerceAtLeast(15L), TimeUnit.SECONDS)

        if (prefs.forceIpv4) {
            builder.dns(Ipv4FirstDns)
        }

        applyProxyIfConfigured(builder, prefs.proxySpec)
        if (prefs.noCheckCertificates) {
            applyTrustAllIfUserRequested(builder)
        }
        return builder.build()
    }

    fun createProbeClient(context: Context): OkHttpClient =
        createBaseClient(readNetworkPrefs(context))
            .newBuilder()
            .cache(null)
            .connectTimeout(12L, TimeUnit.SECONDS)
            .readTimeout(15L, TimeUnit.SECONDS)
            .callTimeout(20L, TimeUnit.SECONDS)
            .build()

    /**
     * Derives a dedicated per-worker client sharing base TLS/DNS/proxy config while giving each
     * segmented Range worker its own TCP connection pool. When [preferHttp1] is true, forces
     * HTTP/1.1 so CDNs open true parallel TCP sockets instead of multiplexing over one HTTP/2 stream.
     */
    fun createWorkerClient(baseClient: OkHttpClient, preferHttp1: Boolean): OkHttpClient {
        val b = baseClient.newBuilder()
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectionPool(ConnectionPool(2, 30L, TimeUnit.SECONDS))
        if (preferHttp1) {
            b.protocols(listOf(Protocol.HTTP_1_1))
        } else {
            b.protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        }
        return b.build()
    }

    fun createAdaptiveClient(context: Context): OkHttpClient =
        createBaseClient(readNetworkPrefs(context))
            .newBuilder()
            .cache(null)
            .connectionPool(ConnectionPool(12, 45L, TimeUnit.SECONDS))
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .build()

    private object Ipv4FirstDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            val v4 = all.filterIsInstance<Inet4Address>()
            return v4.ifEmpty { all }
        }
    }

    private fun applyProxyIfConfigured(builder: OkHttpClient.Builder, rawProxy: String) {
        if (rawProxy.isBlank()) return
        val normalized = if (rawProxy.contains("://")) rawProxy else "http://$rawProxy"
        val uri = runCatching { URI.create(normalized) }.getOrNull() ?: return
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: "http"
        val defaultPort = if (scheme.startsWith("socks")) 1080 else 8080
        val port = if (uri.port in 1..65535) uri.port else defaultPort
        val proxyType = if (scheme.startsWith("socks")) Proxy.Type.SOCKS else Proxy.Type.HTTP
        builder.proxy(Proxy(proxyType, InetSocketAddress.createUnresolved(host, port)))

        val userInfo = uri.userInfo?.takeIf { it.isNotBlank() } ?: return
        val sep = userInfo.indexOf(':')
        val user = if (sep >= 0) userInfo.substring(0, sep) else userInfo
        val pass = if (sep >= 0) userInfo.substring(sep + 1) else ""
        if (proxyType == Proxy.Type.HTTP) {
            builder.proxyAuthenticator(Authenticator { _, response ->
                if (response.request.header("Proxy-Authorization") != null) return@Authenticator null
                val credential = Credentials.basic(user, pass)
                response.request.newBuilder()
                    .header("Proxy-Authorization", credential)
                    .build()
            })
        }
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun applyTrustAllIfUserRequested(builder: OkHttpClient.Builder) {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        runCatching {
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            builder.hostnameVerifier { _, _ -> true }
        }
    }
}
