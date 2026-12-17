package ru.alexalxandrov.media.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URL
import java.net.HttpURLConnection

enum class LiveStreamState {
    LIVE,
    VIDEO_ON_DEMAND,
    UNKNOWN
}

data class LiveStreamInspection(
    val state: LiveStreamState,
    val detail: String
)

object LiveStreamInspector {
    suspend fun inspect(address: String): LiveStreamInspection = withContext(Dispatchers.IO) {
        inspectUrl(address, 0)
    }

    private fun inspectUrl(address: String, depth: Int): LiveStreamInspection {
        if (depth > 1) return LiveStreamInspection(LiveStreamState.UNKNOWN, "Слишком много уровней плейлиста")

        val uri = runCatching { URI(address) }.getOrNull()
            ?: return LiveStreamInspection(LiveStreamState.UNKNOWN, "Некорректный адрес")
        val path = uri.path.orEmpty().lowercase()

        if (path.endsWith(".mp4") || path.endsWith(".mkv") ||
            path.endsWith(".webm") || path.endsWith(".mov")
        ) {
            return LiveStreamInspection(LiveStreamState.VIDEO_ON_DEMAND, "Это видеофайл, не прямой эфир")
        }

        var connection: HttpURLConnection? = null
        return try {
            val activeConnection = (URL(address).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7_000
                readTimeout = 7_000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MediaReceiver/0.3 Android")
                setRequestProperty("Range", "bytes=0-262143")
                setRequestProperty("Accept", "*/*")
            }
            connection = activeConnection
            val code = activeConnection.responseCode
            if (code !in 200..299) {
                return LiveStreamInspection(LiveStreamState.UNKNOWN, "HTTP " + code)
            }

            val contentType = activeConnection.contentType.orEmpty().lowercase()
            val hls = path.endsWith(".m3u8") || contentType.contains("mpegurl")
            val dash = path.endsWith(".mpd") || contentType.contains("dash+xml")

            when {
                hls -> {
                    val body = readLimited(activeConnection, 256 * 1024)
                    val normalized = body.replace("\r", "")
                    if (!normalized.trimStart().startsWith("#EXTM3U")) {
                        return LiveStreamInspection(LiveStreamState.UNKNOWN, "Ответ не является HLS-плейлистом")
                    }

                    if (normalized.contains("#EXT-X-ENDLIST", true) ||
                        normalized.contains("#EXT-X-PLAYLIST-TYPE:VOD", true)
                    ) {
                        return LiveStreamInspection(
                            LiveStreamState.VIDEO_ON_DEMAND,
                            "HLS-плейлист завершён: это запись/VOD"
                        )
                    }

                    val lines = normalized.lines()
                    val variantIndex = lines.indexOfFirst {
                        it.trim().startsWith("#EXT-X-STREAM-INF", true)
                    }
                    if (variantIndex >= 0) {
                        val variant = lines.drop(variantIndex + 1)
                            .firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }
                        if (variant != null) {
                            val resolved = runCatching {
                                URI(activeConnection.url.toString()).resolve(variant.trim()).toString()
                            }.getOrNull()
                            if (resolved != null) return inspectUrl(resolved, depth + 1)
                        }
                    }

                    if (normalized.contains("#EXTINF:", true) ||
                        normalized.contains("#EXT-X-TARGETDURATION:", true)
                    ) {
                        LiveStreamInspection(
                            LiveStreamState.LIVE,
                            "HLS-плейлист обновляется и не содержит ENDLIST"
                        )
                    } else {
                        LiveStreamInspection(LiveStreamState.UNKNOWN, "HLS-плейлист не подтвердил режим live")
                    }
                }

                dash -> {
                    val body = readLimited(activeConnection, 256 * 1024)
                    when {
                        Regex("""<MPD[^>]*type\s*=\s*["']dynamic["']""", RegexOption.IGNORE_CASE)
                            .containsMatchIn(body) ->
                            LiveStreamInspection(LiveStreamState.LIVE, "DASH MPD type=dynamic")
                        Regex("""<MPD[^>]*type\s*=\s*["']static["']""", RegexOption.IGNORE_CASE)
                            .containsMatchIn(body) ->
                            LiveStreamInspection(LiveStreamState.VIDEO_ON_DEMAND, "DASH MPD type=static: это запись/VOD")
                        else ->
                            LiveStreamInspection(LiveStreamState.UNKNOWN, "DASH-плейлист не указал тип потока")
                    }
                }

                contentType.startsWith("video/") ->
                    LiveStreamInspection(LiveStreamState.VIDEO_ON_DEMAND, "Сервер отдаёт конечный видеофайл")

                contentType.startsWith("audio/") && connection.contentLengthLong < 0 ->
                    LiveStreamInspection(LiveStreamState.LIVE, "Потоковое аудио без известной длины")

                else ->
                    LiveStreamInspection(LiveStreamState.UNKNOWN, "Не удалось подтвердить тип потока")
            }
        } catch (error: Exception) {
            LiveStreamInspection(
                LiveStreamState.UNKNOWN,
                error.localizedMessage ?: "Не удалось проверить прямой эфир"
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun readLimited(connection: HttpURLConnection, maxChars: Int): String {
        val output = StringBuilder()
        connection.inputStream.bufferedReader().use { reader ->
            val buffer = CharArray(8 * 1024)
            while (output.length < maxChars) {
                val count = reader.read(buffer, 0, minOf(buffer.size, maxChars - output.length))
                if (count < 0) break
                output.append(buffer, 0, count)
            }
        }
        return output.toString()
    }
}
