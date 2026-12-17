package ru.alexalxandrov.media.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

object NetworkRoute {
    fun description(context: Context): String {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = manager.activeNetwork ?: return "Нет сети"
        val capabilities = manager.getNetworkCapabilities(active) ?: return "Сеть недоступна"
        return if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            "Системный VPN / Tor-маршрут активен"
        } else {
            "Прямое системное подключение"
        }
    }
}
