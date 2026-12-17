package ru.alexalxandrov.media.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.alexalxandrov.media.data.ProbeResult
import ru.alexalxandrov.media.data.SourceStatus
import java.net.HttpURLConnection
import java.net.URL

object SourceProbe {
    suspend fun check(address: String): ProbeResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val parsed = runCatching { URL(address) }.getOrNull()
        if (parsed == null || parsed.protocol !in setOf("http", "https") || parsed.host.isBlank()) {
            return@withContext ProbeResult(SourceStatus.OFFLINE, null, null, 0, "Разрешены только HTTP и HTTPS адреса")
        }

        fun request(method: String): Pair<Int, String?> {
            val connection = (parsed.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 7000
                readTimeout = 7000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MediaReceiver/0.1 Android")
                if (method == "GET") setRequestProperty("Range", "bytes=0-0")
            }
            return try {
                connection.responseCode to connection.contentType
            } finally {
                connection.disconnect()
            }
        }

        try {
            var (code, contentType) = request("HEAD")
            if (code >= 400 && code !in listOf(401, 403)) {
                val fallback = request("GET")
                code = fallback.first
                contentType = fallback.second
            }
            val status = when {
                code in 200..399 -> SourceStatus.ONLINE
                code == 401 || code == 403 -> SourceStatus.PROTECTED
                else -> SourceStatus.OFFLINE
            }
            val message = when (status) {
                SourceStatus.ONLINE -> "HTTP $code"
                SourceStatus.PROTECTED -> "Сервер отвечает, но требует доступ"
                else -> "HTTP $code"
            }
            ProbeResult(status, code, contentType, System.currentTimeMillis() - started, message)
        } catch (error: Exception) {
            ProbeResult(
                SourceStatus.OFFLINE, null, null, System.currentTimeMillis() - started,
                error.localizedMessage ?: error.javaClass.simpleName
            )
        }
    }
}
