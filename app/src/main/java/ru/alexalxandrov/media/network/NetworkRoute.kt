package ru.alexalxandrov.media.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Opens each HTTP request on an underlying non-VPN Android Network first.
 * The ordinary system route (which may be a VPN or Orbot VPN mode) is the fallback.
 * This is per-connection routing; it never disables or reconfigures the user's VPN.
 */
object NetworkRoute {
    fun description(context: Context): String {
        val manager = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = manager.activeNetwork
        val capabilities = active?.let(manager::getNetworkCapabilities)
        val vpnActive = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val directAvailable = directNetworks(manager).isNotEmpty()

        return when {
            vpnActive && directAvailable ->
                "VPN/Tor включён · прямое соединение сначала, VPN — резерв"
            vpnActive ->
                "VPN/Tor включён · физический маршрут недоступен, используется VPN"
            directAvailable -> "Прямое подключение · проверяются Wi‑Fi и мобильная сеть"
            else -> "Системный сетевой маршрут"
        }
    }

    /**
     * Returns a connected HTTP response. When Android currently routes through a VPN,
     * non-VPN networks are tried first. A failed direct attempt falls back to the system
     * network, so the VPN remains available as a second route.
     *
     * Non-2xx HTTP responses are retained as a last resort and returned only after all
     * other routes have been attempted. Callers remain responsible for interpreting status.
     */
    fun openHttpConnection(
        context: Context,
        address: String,
        configure: (HttpURLConnection) -> Unit = {}
    ): HttpURLConnection {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val routes = routeAttempts(manager)
        var lastResponse: HttpURLConnection? = null
        var lastFailure: Throwable? = null

        for (network in routes) {
            var connection: HttpURLConnection? = null
            try {
                val url = URL(address)
                val raw = if (network != null) network.openConnection(url) else url.openConnection()
                connection = raw as? HttpURLConnection
                    ?: throw IOException("Поддерживаются только HTTP(S) адреса")
                connection.connectTimeout = 10_000
                connection.readTimeout = 18_000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", USER_AGENT)
                configure(connection)

                val code = connection.responseCode
                if (code in 200..299) {
                    lastResponse?.disconnect()
                    return connection
                }

                lastResponse?.disconnect()
                lastResponse = connection
            } catch (error: Throwable) {
                connection?.disconnect()
                lastFailure = error
            }
        }

        return lastResponse ?: throw IOException(
            "Не удалось соединиться ни напрямую, ни через системный маршрут: " +
                (lastFailure?.localizedMessage ?: "сеть недоступна"),
            lastFailure
        )
    }

    private fun routeAttempts(manager: ConnectivityManager): List<Network?> {
        val active = manager.activeNetwork
        val activeCapabilities = active?.let(manager::getNetworkCapabilities)
        val vpnActive = activeCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

        val direct = directNetworks(manager).sortedWith(
            compareByDescending<Network> { it == active }
                .thenByDescending { network ->
                    manager.getNetworkCapabilities(network)
                        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                }
        )

        // null means URL.openConnection(), i.e. Android's normal system route.
        // With an active VPN this is deliberately last, after the physical networks.
        return direct.map { it } + listOf(null)
    }

    private fun directNetworks(manager: ConnectivityManager): List<Network> =
        manager.allNetworks.mapNotNull { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return@mapNotNull null
            }
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                return@mapNotNull null
            }
            network
        }.distinct()

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36 MediaReceiver/0.4"
}
