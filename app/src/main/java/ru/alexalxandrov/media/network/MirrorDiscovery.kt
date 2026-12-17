package ru.alexalxandrov.media.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import ru.alexalxandrov.media.data.DiscoveryFeed
import ru.alexalxandrov.media.data.MediaChannel
import ru.alexalxandrov.media.data.MirrorCandidate
import ru.alexalxandrov.media.data.StreamKind
import java.net.URI

class MirrorDiscovery {
    suspend fun scan(feed: DiscoveryFeed, channel: MediaChannel): List<MirrorCandidate> =
        withContext(Dispatchers.IO) {
            val feedUri = runCatching { URI(feed.url) }.getOrNull() ?: return@withContext emptyList()
            if (feedUri.scheme !in setOf("http", "https") || feedUri.host.isNullOrBlank()) {
                return@withContext emptyList()
            }

            runCatching {
                val document = Jsoup.connect(feed.url)
                    .userAgent("MediaReceiver/0.1 (mirror discovery)")
                    .timeout(12_000)
                    .followRedirects(true)
                    .ignoreContentType(true)
                    .get()

                val terms = channel.name.lowercase()
                    .split(Regex("[^\\p{L}\\p{N}]+"))
                    .filter { it.length >= 3 }
                val candidates = linkedMapOf<String, MirrorCandidate>()

                fun consider(raw: String, label: String) {
                    val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return
                    if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return
                    if (uri.userInfo != null) return
                    val clean = URI(uri.scheme, uri.authority, uri.path, uri.query, null).toString()
                    if (clean == feed.url || clean == channel.website) return
                    val searchable = (label + " " + clean).lowercase()
                    val hostMatches = channel.allowedHosts.any { host ->
                        uri.host.equals(host, true) || uri.host.endsWith(".$host", true)
                    }
                    val textMatches = terms.any { searchable.contains(it) }
                    if (!hostMatches && !textMatches) return

                    val kind = when {
                        Regex("vtt|srt|subtitle|caption|transcript", RegexOption.IGNORE_CASE).containsMatchIn(clean) -> StreamKind.TEXT
                        Regex("radio|audio|\\.mp3|\\.aac|\\.ogg", RegexOption.IGNORE_CASE).containsMatchIn(clean) -> StreamKind.RADIO
                        else -> StreamKind.TV
                    }
                    candidates.putIfAbsent(
                        clean,
                        MirrorCandidate(
                            channelId = channel.id,
                            url = clean,
                            kind = kind,
                            foundFrom = feed.url,
                            reason = if (textMatches) "Упоминание канала в источнике обнаружения" else "Совпадение с разрешённым доменом"
                        )
                    )
                }

                document.select("a[href], link[href]").forEach { element ->
                    consider(element.absUrl("href"), element.text())
                }
                document.select("link").forEach { element ->
                    val value = element.text().trim()
                    if (value.startsWith("http")) consider(value, element.text())
                }

                val rawUrls = Regex("https?://[^\\s\\\"'<>]+")
                rawUrls.findAll(document.text()).forEach { match ->
                    consider(match.value.trimEnd('.', ',', ')', ']'), document.text().take(300))
                }
                candidates.values.toList()
            }.getOrDefault(emptyList())
        }
}
