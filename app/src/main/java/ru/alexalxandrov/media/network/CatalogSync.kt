package ru.alexalxandrov.media.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ru.alexalxandrov.media.data.MediaDatabase
import ru.alexalxandrov.media.data.MirrorCandidate
import ru.alexalxandrov.media.data.StreamKind
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class CatalogSyncResult(
    val addedCandidates: Int,
    val version: Int?,
    val error: String? = null
)

object CatalogSync {
    private val endpoints = listOf(
        "https://raw.githubusercontent.com/alexalxandrov/media/main/catalog/catalog.json",
        "https://cdn.jsdelivr.net/gh/alexalxandrov/media@main/catalog/catalog.json"
    )

    suspend fun update(database: MediaDatabase): CatalogSyncResult = withContext(Dispatchers.IO) {
        var lastError = "Каталог пока недоступен"
        for (endpoint in endpoints) {
            try {
                val connection = URL(endpoint).openConnection() as HttpURLConnection
                connection.connectTimeout = 8000
                connection.readTimeout = 10000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", "MediaReceiver/0.1 Android")
                val payload = try {
                    if (connection.responseCode !in 200..299) {
                        throw IllegalStateException("HTTP ${connection.responseCode}")
                    }
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }

                val document = JSONObject(payload)
                require(document.optInt("schemaVersion", -1) == 1) { "Неподдерживаемая схема каталога" }
                val version = document.optInt("version", 0)
                val entries = document.optJSONArray("sources")
                val knownChannels = database.allChannels().associateBy { it.id }
                var added = 0

                if (entries != null) {
                    for (index in 0 until entries.length()) {
                        val item = entries.optJSONObject(index) ?: continue
                        val channelId = item.optString("channelId")
                        if (knownChannels[channelId] == null) continue
                        val address = item.optString("url")
                        val uri = runCatching { URI(address) }.getOrNull() ?: continue
                        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) continue
                        val kind = StreamKind.from(item.optString("kind"))
                        val label = item.optString("label", "Общий каталог")
                        val candidate = MirrorCandidate(
                            channelId = channelId,
                            url = address,
                            kind = kind,
                            foundFrom = endpoint,
                            reason = "Общий каталог v${version}: ${label}. Требует проверки."
                        )
                        if (database.addCandidate(candidate)) added++
                    }
                }
                return@withContext CatalogSyncResult(added, version)
            } catch (error: Exception) {
                lastError = error.localizedMessage ?: error.javaClass.simpleName
            }
        }
        CatalogSyncResult(0, null, "Не удалось обновить каталог: $lastError")
    }
}
