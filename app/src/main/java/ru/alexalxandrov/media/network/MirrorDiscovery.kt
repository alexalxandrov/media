package ru.alexalxandrov.media.network

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import ru.alexalxandrov.media.data.DiscoveryFeed
import ru.alexalxandrov.media.data.MediaChannel
import ru.alexalxandrov.media.data.MirrorCandidate
import ru.alexalxandrov.media.data.StreamKind
import ru.alexalxandrov.media.logging.AppLog
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class DiscoveryReport(
    val candidates: List<MirrorCandidate>,
    val searchRequests: Int,
    val resultPagesVisited: Int,
    val feedsScanned: Int,
    val errors: List<String>
)

/**
 * Direct-first discovery: every search-engine and page request tries non-VPN Android
 * networks first, then the normal system route (including an enabled VPN/Orbot).
 *
 * Search is intentionally broad. Search-result snippets are not required to contain
 * the exact channel name; the page itself is checked before extracting stream URLs.
 */
class MirrorDiscovery(private val context: Context) {
    private data class SearchHit(
        val url: String,
        val title: String,
        val snippet: String,
        val engine: String
    )

    private data class ProviderResult(
        val engine: String,
        val query: String,
        val hits: List<SearchHit>,
        val error: String? = null
    )

    suspend fun scanChannel(
        channel: MediaChannel,
        feeds: List<DiscoveryFeed> = emptyList()
    ): DiscoveryReport = withContext(Dispatchers.IO) {
        val candidates = linkedMapOf<String, MirrorCandidate>()
        val errors = mutableListOf<String>()
        builtInCandidates(channel).forEach { candidates.putIfAbsent(it.url, it) }

        val queries = searchQueries(channel)
        val requests = listOf(
            "Bing RSS" to { q: String -> searchBing(q) },
            "DuckDuckGo" to { q: String -> searchDuckDuckGo(q) },
            "Google News RSS" to { q: String -> searchGoogleNews(q) },
            "Yandex" to { q: String -> searchYandex(q, channel) },
            "Jina Search" to { q: String -> searchJina(q) }
        )

        AppLog.info("Поиск зеркал", "Начинаю поиск для «${channel.name}»: ${queries.size} поисковых фраз, ${requests.size} систем.")
        val providerResults = coroutineScope {
            requests.flatMap { (engine, search) ->
                queries.map { query ->
                    async {
                        runCatching { search(query) }.fold(
                            { ProviderResult(engine, query, it) },
                            { ProviderResult(engine, query, emptyList(), shortError(it)) }
                        )
                    }
                }
            }.awaitAll()
        }
        providerResults.forEach { result ->
            if (result.error != null) {
                val line = "${result.engine}: ошибка запроса «${result.query.take(70)}»: ${result.error}"
                errors += line
                AppLog.warning("Поиск · ${result.engine}", line)
            } else {
                AppLog.info("Поиск · ${result.engine}", "Фраза «${result.query.take(80)}»: найдено страниц — ${result.hits.size}.")
            }
        }

        val hits = (builtInPages(channel) + providerResults.flatMap { it.hits })
            .distinctBy { it.url }
            .take(MAX_RESULT_PAGES)
        AppLog.info("Поиск зеркал", "Получено ${hits.size} уникальных страниц для проверки; всего результатов поисковиков — ${providerResults.sumOf { it.hits.size }}.")

        val pageCandidates = coroutineScope {
            hits.map { hit -> async { scanSearchHit(hit, channel) } }.awaitAll()
        }
        val extractedCount = pageCandidates.sumOf { it.size }
        pageCandidates.flatten().forEach { candidates.putIfAbsent(it.url, it) }
        AppLog.info("Поиск зеркал", "Из страниц извлечено медиакандидатов: ${extractedCount}.")

        var feedsScanned = 0
        feeds.filter { it.enabled && it.channelId == channel.id }.forEach { feed ->
            feedsScanned++
            runCatching { scanConfiguredFeed(feed, channel) }
                .onSuccess { found -> found.forEach { candidates.putIfAbsent(it.url, it) } }
                .onFailure { errors += "Лента " + feed.url + ": " + shortError(it) }
        }

        val liveCandidates = mutableListOf<MirrorCandidate>()
        var vodSkipped = 0
        for (candidate in candidates.values.take(MAX_LIVE_CHECKS)) {
            val inspection = LiveStreamInspector.inspect(candidate.url, context)
            if (inspection.state == LiveStreamState.VIDEO_ON_DEMAND) {
                vodSkipped++
            } else {
                liveCandidates += candidate.copy(
                    reason = candidate.reason + " Проверка: " + inspection.detail
                )
            }
        }
        if (vodSkipped > 0) errors += "Отброшено записей/VOD: " + vodSkipped

        AppLog.info("Поиск зеркал", "Проверка завершена для «${channel.name}»: поисковых запросов — ${providerResults.size}, страниц — ${hits.size}, кандидатов — ${liveCandidates.size}, отброшено записей/VOD — ${vodSkipped}.")
        DiscoveryReport(
            candidates = liveCandidates,
            searchRequests = providerResults.size,
            resultPagesVisited = hits.size,
            feedsScanned = feedsScanned,
            errors = errors.distinct().take(8)
        )
    }

    suspend fun scan(feed: DiscoveryFeed, channel: MediaChannel): List<MirrorCandidate> =
        scanChannel(channel, listOf(feed)).candidates

    private fun searchQueries(channel: MediaChannel): List<String> = when (channel.id) {
        "tvrain" -> listOf(
            "\"Телеканал Дождь\" прямой эфир смотреть онлайн",
            "TV Rain live stream HLS playlist m3u8",
            "Дождь телеканал поток трансляция зеркало live"
        )
        "radiosvoboda" -> listOf(
            "\"Радио Свобода\" прямой эфир слушать онлайн",
            "Radio Svoboda Russian live audio stream HLS",
            "Radio Free Europe Russian radio live stream m3u8"
        )
        else -> listOf(channel.name + " прямой эфир stream m3u8")
    }

    private fun aliases(channel: MediaChannel): List<String> = when (channel.id) {
        "tvrain" -> listOf("дождь", "tv rain", "tvrain.tv", "wl.tvrain.tv")
        "radiosvoboda" -> listOf(
            "радио свобода", "radio svoboda", "radio free europe",
            "svoboda.org", "rfe-ingest.akamaized.net"
        )
        else -> listOf(channel.name.lowercase())
    }

    private fun isRelevant(value: String, channel: MediaChannel): Boolean {
        val normalized = value.lowercase()
        return aliases(channel).any { normalized.contains(it.lowercase()) }
    }

    private fun builtInPages(channel: MediaChannel): List<SearchHit> {
        val pages = when (channel.id) {
            "tvrain" -> listOf(
                "https://tvrain.tv/",
                "https://tvrain.tv/live/"
            )
            "radiosvoboda" -> listOf(
                "https://www.svoboda.org/radio/digitalaudio",
                "https://www.svoboda.org/t/282.html",
                "https://www.svoboda.org/rssfeeds"
            )
            else -> listOf(channel.website)
        }
        return pages.map { address ->
            SearchHit(address, channel.name + " · официальный эфир", channel.description, "официальная страница")
        }
    }

    private fun builtInCandidates(channel: MediaChannel): List<MirrorCandidate> = when (channel.id) {
        "tvrain" -> listOf(
            MirrorCandidate(
                channelId = channel.id,
                url = "https://wl.tvrain.tv/transcode/ngrp:ses_all/playlist.m3u8",
                kind = StreamKind.TV,
                foundFrom = "Публично опубликованный основной HLS-адрес TV Rain",
                reason = "Кандидат основного потока Дождя. Адрес требует проверки доступности и live."
            ),
            MirrorCandidate(
                channelId = channel.id,
                url = "https://stream.tvrain.tv/live/tvrain.m3u8",
                kind = StreamKind.TV,
                foundFrom = "Альтернативный адрес из стороннего списка IPTV",
                reason = "Неофициально опубликованный резервный URL. Не включать без успешной проверки HLS и воспроизведения."
            ),
            MirrorCandidate(
                channelId = channel.id,
                url = "https://stream.tvrain.tv/hls/tvrain_live.m3u8",
                kind = StreamKind.TV,
                foundFrom = "Альтернативный адрес из стороннего списка IPTV",
                reason = "Неофициально опубликованный резервный URL. Не включать без успешной проверки HLS и воспроизведения."
            )
        )
        "radiosvoboda" -> listOf(
            MirrorCandidate(
                channelId = channel.id,
                url = "https://rfe-ingest.akamaized.net/hls/live/2035254/axia04/playlist.m3u8",
                kind = StreamKind.RADIO,
                foundFrom = "Публичный HLS-адрес аудиоэфира Radio Svoboda",
                reason = "Кандидат аудиопотока Радио Свобода. Адрес требует проверки доступности и live."
            )
        )
        else -> emptyList()
    }

    private fun searchBing(query: String): List<SearchHit> {
        val address = "https://www.bing.com/search?format=rss&q=" + encode(query)
        val document = fetchDocument(address, Parser.xmlParser()) ?: return emptyList()
        return document.select("item").mapNotNull { item ->
            val title = item.selectFirst("title")?.text().orEmpty().trim()
            val link = item.selectFirst("link")?.text().orEmpty().trim()
            val snippet = item.selectFirst("description")?.text().orEmpty().trim()
            val clean = safeUrl(link) ?: return@mapNotNull null
            if (title.isBlank() || isSearchHost(clean)) return@mapNotNull null
            SearchHit(clean, title, snippet, "Bing RSS")
        }
    }

    private fun searchGoogleNews(query: String): List<SearchHit> {
        val address = "https://news.google.com/rss/search?q=" + encode(query) +
            "&hl=ru&gl=RU&ceid=RU:ru"
        val document = fetchDocument(address, Parser.xmlParser()) ?: return emptyList()
        return document.select("item").mapNotNull { item ->
            val title = item.selectFirst("title")?.text().orEmpty().trim()
            val link = item.selectFirst("link")?.text().orEmpty().trim()
            val snippet = item.selectFirst("description")?.text().orEmpty().trim()
            val clean = safeUrl(link) ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            SearchHit(clean, title, snippet, "Google News RSS")
        }
    }

    private fun searchDuckDuckGo(query: String): List<SearchHit> {
        val address = "https://html.duckduckgo.com/html/?q=" + encode(query)
        val document = fetchDocument(address) ?: return emptyList()
        return document.select(".result").mapNotNull { result ->
            val anchor = result.selectFirst("a.result__a") ?: return@mapNotNull null
            val raw = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            val clean = safeUrl(unwrapDuckDuckGo(raw)) ?: return@mapNotNull null
            if (isSearchHost(clean)) return@mapNotNull null
            SearchHit(
                clean,
                anchor.text().trim(),
                result.selectFirst(".result__snippet")?.text().orEmpty(),
                "DuckDuckGo"
            )
        }.distinctBy { it.url }.take(30)
    }

    private fun searchYandex(query: String, channel: MediaChannel): List<SearchHit> {
        val address = "https://yandex.ru/search/?text=" + encode(query)
        val document = fetchDocument(address) ?: return emptyList()
        return document.select("li.serp-item a[href], .Organic a[href], .serp-list a[href], a.Link[href]")
            .mapNotNull { anchor ->
                val raw = anchor.absUrl("href").ifBlank { anchor.attr("href") }
                val clean = safeUrl(unwrapYandex(raw)) ?: return@mapNotNull null
                if (isSearchHost(clean)) return@mapNotNull null
                val title = anchor.text().trim()
                val contextText = anchor.closest("li.serp-item, .Organic, .serp-item")?.text().orEmpty()
                if (title.length < 5) return@mapNotNull null
                SearchHit(clean, title.take(200), contextText.take(600), "Yandex")
            }.distinctBy { it.url }.take(25)
    }

    private fun searchJina(query: String): List<SearchHit> {
        val address = "https://s.jina.ai/" + encode(query)
        val text = fetchText(address, MAX_SEARCH_CHARS) ?: return emptyList()
        val lines = text.lines()
        val urls = Regex("""https?://[^\s<>()]+""", RegexOption.IGNORE_CASE)
            .findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ':', ')', ']', '"', '}') }
            .filter { safeUrl(it) != null && !isSearchHost(it) && !it.contains("jina.ai") }
            .distinct()
            .take(35)
            .toList()

        return urls.map { url ->
            val index = lines.indexOfFirst { it.contains(url) }
            val title = if (index > 0) lines[index - 1].trim().take(200) else url
            val snippet = if (index >= 0) lines[index].trim().take(500) else ""
            SearchHit(url, title, snippet, "Jina Search")
        }
    }

    private suspend fun scanSearchHit(
        hit: SearchHit,
        channel: MediaChannel
    ): List<MirrorCandidate> = withContext(Dispatchers.IO) {
        // Search queries are channel-specific; media URLs are kept as review-only
        // candidates even when the result title omits the broadcaster's name.
        val direct = candidateForMediaUrl(
            hit.url, null, channel, hit.engine,
            "Прямая медиассылка из поисковой выдачи по запросу канала"
        )
        if (direct != null) return@withContext listOf(direct)

        val pageUrl = safeUrl(hit.url) ?: return@withContext emptyList()
        if (isSearchHost(pageUrl)) return@withContext emptyList()

        val fetched = fetchPage(pageUrl) ?: return@withContext emptyList()
        val document = Jsoup.parse(fetched, pageUrl)
        val pageContext = hit.title + " " + hit.snippet + " " +
            document.title() + " " + document.text().take(3500) + " " + pageUrl
        // Do not reject an entire result because its title or landing page omits
        // the channel alias. The search phrase itself is channel-scoped and every
        // extracted URL remains a candidate that the user must review before use.
        extractMediaCandidates(
            fetched, document, pageUrl, channel,
            hit.engine + " · " + pageUrl,
            "Поток извлечён из публичной страницы; перед включением проверь его"
        )
    }

    private suspend fun scanConfiguredFeed(
        feed: DiscoveryFeed,
        channel: MediaChannel
    ): List<MirrorCandidate> = withContext(Dispatchers.IO) {
        val feedUrl = safeUrl(feed.url) ?: return@withContext emptyList()
        val page = fetchPage(feedUrl) ?: return@withContext emptyList()
        val document = Jsoup.parse(page, feedUrl)
        val found = linkedMapOf<String, MirrorCandidate>()

        extractMediaCandidates(
            page, document, feedUrl, channel, feedUrl, "Прямая медиассылка из настроенной ленты"
        ).forEach { found.putIfAbsent(it.url, it) }

        document.select("item, entry").forEach { item ->
            val link = item.selectFirst("link")
            val raw = link?.attr("href")?.takeIf { it.isNotBlank() } ?: link?.text().orEmpty()
            if (raw.isNotBlank() && isRelevant(item.text(), channel)) {
                safeUrl(raw, feedUrl)?.let { url ->
                    scanSearchHit(SearchHit(url, item.text().take(200), item.text().take(600), "настроенная лента"), channel)
                        .forEach { found.putIfAbsent(it.url, it) }
                }
            }
        }
        found.values.toList()
    }

    private fun fetchPage(address: String): String? {
        fetchText(address, MAX_PAGE_CHARS)?.let { direct ->
            if (direct.isNotBlank()) return direct
        }
        // Reader is only a text fallback, never represented as a media URL or a VPN.
        return fetchText("https://r.jina.ai/" + address, MAX_PAGE_CHARS)
    }

    private fun fetchDocument(address: String, parser: Parser = Parser.htmlParser()): Document? {
        val text = fetchText(address, MAX_SEARCH_CHARS) ?: return null
        return runCatching { Jsoup.parse(text, address, parser) }.getOrNull()
    }

    private fun fetchText(address: String, maxChars: Int): String? {
        return try {
            val connection = NetworkRoute.openHttpConnection(context, address) { request ->
                request.setRequestProperty(
                    "Accept",
                    "text/html,application/xhtml+xml,application/rss+xml,application/atom+xml,application/xml,text/plain,*/*"
                )
            }
            try {
                connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                    val output = StringBuilder()
                    val buffer = CharArray(8192)
                    while (output.length < maxChars) {
                        val count = reader.read(buffer, 0, minOf(buffer.size, maxChars - output.length))
                        if (count < 0) break
                        output.append(buffer, 0, count)
                    }
                    output.toString()
                }
            } finally {
                connection.disconnect()
            }
        } catch (error: Exception) {
            val host = runCatching { URI(address).host }.getOrNull() ?: "неизвестный сервер"
            AppLog.warning("Сеть поиска", "Не удалось получить ответ от $host: ${shortError(error)}")
            null
        }
    }

    private fun extractMediaCandidates(
        html: String,
        document: Document,
        baseUrl: String,
        channel: MediaChannel,
        foundFrom: String,
        reason: String
    ): List<MirrorCandidate> {
        val found = linkedMapOf<String, MirrorCandidate>()

        fun add(raw: String, mime: String? = null) {
            val url = safeUrl(raw, baseUrl) ?: return
            val candidate = candidateForMediaUrl(url, mime, channel, foundFrom, reason) ?: return
            found.putIfAbsent(candidate.url, candidate)
        }

        document.select("video[src], audio[src], source[src], video source[src], audio source[src]")
            .forEach { element ->
                add(element.absUrl("src").ifBlank { element.attr("src") }, element.attr("type"))
            }
        document.select("a[href], link[href]").forEach { element ->
            val href = element.absUrl("href").ifBlank { element.attr("href") }
            if (hasMediaExtension(href)) add(href)
        }

        val normalized = html.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        val pattern = Regex(
            """https?://[^\s"'<>\\]+?\.(?:m3u8|mpd|mp3|aac|ogg|opus|m4a)(?:\?[^\s"'<>]*)?""",
            RegexOption.IGNORE_CASE
        )
        pattern.findAll(normalized).take(MAX_MEDIA_URLS_PER_PAGE).forEach {
            add(it.value.trimEnd('.', ',', ';', ')', ']', '}', '"'))
        }

        if (found.isEmpty()) {
            // Some sites expose only relative playlist paths in their page scripts.
            val relativePattern = Regex(
                """["']([^"']+?\.(?:m3u8|mpd|mp3|aac|ogg|opus|m4a)(?:\?[^"']*)?)["']""",
                RegexOption.IGNORE_CASE
            )
            relativePattern.findAll(normalized).take(MAX_MEDIA_URLS_PER_PAGE).forEach {
                add(it.groupValues[1])
            }
        }
        return found.values.toList()
    }

    private fun candidateForMediaUrl(
        rawUrl: String,
        mimeType: String?,
        channel: MediaChannel,
        foundFrom: String,
        reason: String
    ): MirrorCandidate? {
        val url = safeUrl(rawUrl) ?: return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val extension = uri.path.orEmpty().lowercase().substringAfterLast('.', "")
        val mime = mimeType.orEmpty().lowercase()
        val kind = when {
            mime.startsWith("audio/") || extension in AUDIO_EXTENSIONS -> StreamKind.RADIO
            extension in VIDEO_EXTENSIONS || mime.startsWith("video/") ||
                mime.contains("mpegurl") || mime.contains("dash+xml") -> StreamKind.TV
            else -> return null
        }
        return MirrorCandidate(
            channelId = channel.id,
            url = url,
            kind = kind,
            foundFrom = foundFrom,
            reason = reason + ". Тип: " + kind.label + "; проверь доступность и live."
        )
    }

    private fun isKnownStreamHost(address: String, channel: MediaChannel): Boolean {
        val host = runCatching { URI(address).host.orEmpty().lowercase() }.getOrDefault("")
        return when (channel.id) {
            "tvrain" -> host == "wl.tvrain.tv" || host.endsWith(".tvrain.tv")
            "radiosvoboda" -> host == "rfe-ingest.akamaized.net"
            else -> false
        }
    }

    private fun hasMediaExtension(address: String): Boolean {
        val path = runCatching { URI(address).path.orEmpty().lowercase() }.getOrDefault("")
        return path.substringAfterLast('.', "") in (AUDIO_EXTENSIONS + VIDEO_EXTENSIONS)
    }

    private fun safeUrl(raw: String, baseUrl: String? = null): String? {
        val value = raw.trim().replace("&amp;", "&").replace("\\/", "/")
        if (value.isBlank()) return null
        val uri = runCatching {
            if (baseUrl != null) URI(baseUrl).resolve(value) else URI(value)
        }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https") ||
            uri.host.isNullOrBlank() || uri.userInfo != null) return null
        val host = uri.host.lowercase()
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return null
        if (isPrivateIpv4(host)) return null
        return runCatching { uri.normalize().toASCIIString().substringBefore("#") }.getOrNull()
    }

    private fun isPrivateIpv4(host: String): Boolean {
        if (!host.matches(Regex("""\d{1,3}(?:\.\d{1,3}){3}"""))) return false
        val parts = host.split(".").map { it.toIntOrNull() ?: return true }
        if (parts.any { it !in 0..255 }) return true
        return parts[0] == 0 || parts[0] == 10 || parts[0] == 127 ||
            (parts[0] == 169 && parts[1] == 254) ||
            (parts[0] == 172 && parts[1] in 16..31) ||
            (parts[0] == 192 && parts[1] == 168) || parts[0] >= 224
    }

    private fun isSearchHost(address: String): Boolean {
        val host = runCatching { URI(address).host?.lowercase() }.getOrNull() ?: return true
        if (host == "news.google.com" || host.endsWith(".news.google.com")) return false
        return listOf(
            "bing.com", "duckduckgo.com", "google.com", "yandex.ru",
            "search.brave.com", "microsoft.com", "jina.ai"
        ).any { host == it || host.endsWith("." + it) }
    }

    private fun unwrapDuckDuckGo(raw: String): String = runCatching {
        val uri = URI(raw)
        if (!uri.host.orEmpty().contains("duckduckgo.com")) return@runCatching raw
        val encoded = uri.rawQuery.orEmpty().split("&")
            .firstOrNull { it.startsWith("uddg=") }?.substringAfter("uddg=")
            ?: return@runCatching raw
        URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
    }.getOrDefault(raw)

    private fun unwrapYandex(raw: String): String = runCatching {
        val uri = URI(raw)
        if (!uri.host.orEmpty().contains("yandex.")) return@runCatching raw
        val encoded = uri.rawQuery.orEmpty().split("&")
            .firstOrNull { it.startsWith("url=") || it.startsWith("target=") }
            ?.substringAfter("=") ?: return@runCatching raw
        URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
    }.getOrDefault(raw)

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun shortError(error: Throwable): String =
        (error.localizedMessage ?: error.javaClass.simpleName).take(160)

    private companion object {
        const val MAX_SEARCH_CHARS = 2_500_000
        const val MAX_PAGE_CHARS = 3_000_000
        const val MAX_RESULT_PAGES = 50
        const val MAX_LIVE_CHECKS = 42
        const val MAX_MEDIA_URLS_PER_PAGE = 60
        const val USER_AGENT = "MediaReceiver/0.4 Android"
        val AUDIO_EXTENSIONS = setOf("mp3", "aac", "ogg", "opus", "m4a")
        val VIDEO_EXTENSIONS = setOf("m3u8", "mpd")
    }
}
