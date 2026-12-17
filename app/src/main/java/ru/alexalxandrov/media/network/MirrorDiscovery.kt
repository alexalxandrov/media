package ru.alexalxandrov.media.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import ru.alexalxandrov.media.data.DiscoveryFeed
import ru.alexalxandrov.media.data.MediaChannel
import ru.alexalxandrov.media.data.MirrorCandidate
import ru.alexalxandrov.media.data.StreamKind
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

class MirrorDiscovery {
    private data class SearchHit(
        val url: String,
        val title: String,
        val snippet: String,
        val engine: String
    )

    private data class ProviderResult(
        val engine: String,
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
        val query = searchQuery(channel)

        val providerResults = coroutineScope {
            listOf(
                async {
                    runCatching { searchBing(query) }.fold(
                        { ProviderResult("Bing RSS", it) },
                        { ProviderResult("Bing RSS", emptyList(), shortError(it)) }
                    )
                },
                async {
                    runCatching { searchDuckDuckGo(query) }.fold(
                        { ProviderResult("DuckDuckGo HTML", it) },
                        { ProviderResult("DuckDuckGo HTML", emptyList(), shortError(it)) }
                    )
                },
                async {
                    runCatching { searchJina(query) }.fold(
                        { ProviderResult("Jina Search", it) },
                        { ProviderResult("Jina Search", emptyList(), shortError(it)) }
                    )
                },
                async {
                    runCatching { searchGoogleNews(query) }.fold(
                        { ProviderResult("Google News RSS", it) },
                        { ProviderResult("Google News RSS", emptyList(), shortError(it)) }
                    )
                },
                async {
                    runCatching { searchYandex(query, channel) }.fold(
                        { ProviderResult("Yandex", it) },
                        { ProviderResult("Yandex", emptyList(), shortError(it)) }
                    )
                }
            ).awaitAll()
        }

        providerResults.forEach { result ->
            result.error?.let { errors += "${result.engine}: $it" }
        }

        val hits = (builtInPages(channel) + providerResults.flatMap { it.hits })
            .filter { isRelevant(it.title + " " + it.snippet + " " + it.url, channel) }
            .distinctBy { it.url }
            .take(MAX_RESULT_PAGES)

        val pageCandidates = coroutineScope {
            hits.map { hit ->
                async { scanSearchHit(hit, channel) }
            }.awaitAll()
        }
        pageCandidates.flatten().forEach { candidates.putIfAbsent(it.url, it) }

        var feedsScanned = 0
        feeds.filter { it.enabled && it.channelId == channel.id }.forEach { feed ->
            feedsScanned++
            val feedResult = runCatching { scanConfiguredFeed(feed, channel) }
            feedResult.onSuccess { found ->
                found.forEach { candidates.putIfAbsent(it.url, it) }
            }.onFailure {
                errors += "Лента ${feed.url}: ${shortError(it)}"
            }
        }

        val liveCandidates = mutableListOf<MirrorCandidate>()
        var vodSkipped = 0
        for (candidate in candidates.values.take(MAX_LIVE_CHECKS)) {
            val inspection = LiveStreamInspector.inspect(candidate.url)
            if (inspection.state == LiveStreamState.VIDEO_ON_DEMAND) {
                vodSkipped++
            } else {
                liveCandidates += candidate
            }
        }
        if (vodSkipped > 0) {
            errors += "Отброшено записей/VOD: $vodSkipped"
        }

        DiscoveryReport(
            candidates = liveCandidates,
            searchRequests = providerResults.size,
            resultPagesVisited = hits.size,
            feedsScanned = feedsScanned,
            errors = errors.take(6)
        )
    }

    suspend fun scan(feed: DiscoveryFeed, channel: MediaChannel): List<MirrorCandidate> =
        scanChannel(channel, listOf(feed)).candidates

    private fun searchQuery(channel: MediaChannel): String {
        val phrase = when (channel.id) {
            "tvrain" -> "\"Телеканал Дождь\" OR \"TV Rain\""
            "currenttime" -> "\"Настоящее Время\" OR \"Current Time TV\""
            "radiosvoboda" -> "\"Радио Свобода\" OR \"Radio Svoboda\""
            "dwru" -> "\"DW на русском\" OR \"DW Russian\""
            "rtvi" -> "\"RTVI\""
            "belsat" -> "\"Belsat TV\" OR \"Белсат\""
            else -> "\"${channel.name}\""
        }
        return "$phrase (\"прямой эфир\" OR \"смотреть онлайн\" OR live OR stream OR трансляция) (зеркало OR mirror OR m3u8 OR HLS)"
    }

    private fun aliases(channel: MediaChannel): List<String> = when (channel.id) {
        "tvrain" -> listOf("телеканал дождь", "tv rain", "tvrain", "дождь")
        "currenttime" -> listOf("настоящее время", "current time", "currenttime")
        "radiosvoboda" -> listOf("радио свобода", "radio svoboda", "radio free europe", "svoboda.org")
        "dwru" -> listOf("dw на русском", "dw russian", "deutsche welle", "dw.com", "access unlocked")
        "rtvi" -> listOf("rtvi", "ртви")
        "belsat" -> listOf("belsat", "белсат")
        else -> listOf(channel.name.lowercase())
    }

    private fun isRelevant(text: String, channel: MediaChannel): Boolean {
        val normalized = text.lowercase()
        return aliases(channel).any { normalized.contains(it.lowercase()) }
    }

    private fun searchGoogleNews(query: String): List<SearchHit> {
        val address = "https://news.google.com/rss/search?q=" + encode(query) +
            "&hl=ru&gl=RU&ceid=RU:ru"
        val document = Jsoup.connect(address)
            .userAgent(USER_AGENT)
            .timeout(12_000)
            .maxBodySize(2_000_000)
            .ignoreHttpErrors(false)
            .parser(Parser.xmlParser())
            .get()
        return document.select("item").mapNotNull { item ->
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            val link = item.selectFirst("link")?.text()?.trim().orEmpty()
            val description = item.selectFirst("description")?.text()?.trim().orEmpty()
            val clean = safeUrl(link) ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            SearchHit(clean, title, description, "Google News RSS")
        }
    }

    private fun searchYandex(query: String, channel: MediaChannel): List<SearchHit> {
        val address = "https://yandex.ru/search/?text=" + encode(query)
        val document = Jsoup.connect(address)
            .userAgent(USER_AGENT)
            .timeout(12_000)
            .maxBodySize(2_000_000)
            .ignoreHttpErrors(false)
            .get()
        val anchors = document.select(
            "li.serp-item a[href], .Organic a[href], .serp-list a[href], a.Link[href], a[href]"
        )
        return anchors.mapNotNull { anchor ->
            val raw = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            val target = unwrapYandex(raw)
            val clean = safeUrl(target) ?: return@mapNotNull null
            if (isSearchHost(clean)) return@mapNotNull null
            val title = anchor.text().trim()
            if (title.length < 10) return@mapNotNull null
            val context = anchor.closest("li.serp-item, .Organic, .serp-item")
                ?.text().orEmpty()
            if (!isRelevant(title + " " + context + " " + clean, channel)) return@mapNotNull null
            SearchHit(clean, title.take(200), context.take(500), "Yandex")
        }.distinctBy { it.url }.take(20)
    }

    private fun unwrapYandex(raw: String): String {
        return runCatching {
            val uri = URI(raw)
            val host = uri.host.orEmpty().lowercase()
            if (!host.contains("yandex.")) return@runCatching raw
            val encoded = uri.rawQuery.orEmpty().split("&")
                .firstOrNull { it.startsWith("url=") || it.startsWith("target=") }
                ?.substringAfter("=")
                ?: return@runCatching raw
            URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
    }

    private fun searchJina(query: String): List<SearchHit> {
        val address = "https://s.jina.ai/" + encode(query)
        val response = Jsoup.connect(address)
            .userAgent(USER_AGENT)
            .timeout(18_000)
            .maxBodySize(2_500_000)
            .ignoreHttpErrors(false)
            .get()
        val text = response.text()
        val lines = text.lines()
        val urls = Regex("""https?://[^\s<>()]+""", RegexOption.IGNORE_CASE)
            .findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ':', ')', ']', '"') }
            .filter { safeUrl(it) != null && !isSearchHost(it) && !it.contains("jina.ai") }
            .distinct()
            .take(30)
            .toList()

        return urls.map { url ->
            val lineIndex = lines.indexOfFirst { it.contains(url) }
            val title = if (lineIndex > 0) lines[lineIndex - 1].trim().take(180) else url
            val snippet = if (lineIndex >= 0) lines[lineIndex].trim().take(500) else ""
            SearchHit(url, title, snippet, "Jina Search")
        }
    }

    private fun builtInPages(channel: MediaChannel): List<SearchHit> {
        val pages = when (channel.id) {
            "tvrain" -> listOf("https://tvrain.tv/live/")
            "currenttime" -> listOf("https://www.currenttime.tv/p/6018.html")
            "radiosvoboda" -> listOf("https://www.svoboda.org/rssfeeds")
            "dwru" -> listOf("https://static.dw.com/display/25/11/access-unlocked/ru/index.html")
            "rtvi" -> listOf("https://rtvi.com/")
            "belsat" -> listOf("https://belsat.eu/ru/")
            else -> listOf(channel.website)
        }
        return pages.map { url ->
            SearchHit(
                url = url,
                title = channel.name + " · официальная страница",
                snippet = channel.description + " официальная страница / лента",
                engine = "официальный источник"
            )
        }
    }

    private fun builtInCandidates(channel: MediaChannel): List<MirrorCandidate> {
        if (channel.id != "currenttime") return emptyList()
        return listOf(
            MirrorCandidate(
                channelId = channel.id,
                url = "https://rfe-ingest.akamaized.net/hls/live/2033043/tvmc05/master.m3u8",
                kind = StreamKind.TV,
                foundFrom = "Официальная страница Current Time · HLS primary",
                reason = "Официальный основной HLS-поток телеканала. Проверить доступность и live."
            ),
            MirrorCandidate(
                channelId = channel.id,
                url = "https://rfe-ingest.akamaized.net/hls/live/2033043/tvmc05/playlist.m3u8",
                kind = StreamKind.TV,
                foundFrom = "Официальная страница Current Time · HLS primary",
                reason = "Официальный основной HLS-поток телеканала. Проверить доступность и live."
            ),
            MirrorCandidate(
                channelId = channel.id,
                url = "https://rfe-ingest.akamaized.net/hls/live/2033043-b/tvmc05/playlist.m3u8",
                kind = StreamKind.TV,
                foundFrom = "Официальная страница Current Time · HLS backup",
                reason = "Официальный резервный HLS-поток телеканала. Проверить доступность и live."
            )
        )
    }

    private fun searchBing(query: String): List<SearchHit> {
        val url = "https://www.bing.com/search?format=rss&q=${encode(query)}"
        val document = Jsoup.connect(url)
            .userAgent(USER_AGENT)
            .timeout(10_000)
            .maxBodySize(1_500_000)
            .ignoreHttpErrors(false)
            .parser(Parser.xmlParser())
            .get()

        return document.select("item").mapNotNull { item ->
            val link = item.selectFirst("link")?.text()?.trim().orEmpty()
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            val snippet = item.selectFirst("description")?.text()?.trim().orEmpty()
            val clean = safeUrl(link) ?: return@mapNotNull null
            if (isSearchHost(clean)) return@mapNotNull null
            SearchHit(clean, title, snippet, "Bing RSS")
        }
    }

    private fun searchDuckDuckGo(query: String): List<SearchHit> {
        val url = "https://html.duckduckgo.com/html/?q=${encode(query)}"
        val document = Jsoup.connect(url)
            .userAgent(USER_AGENT)
            .timeout(10_000)
            .maxBodySize(1_500_000)
            .ignoreHttpErrors(false)
            .get()

        return document.select(".result").mapNotNull { result ->
            val anchor = result.selectFirst("a.result__a") ?: return@mapNotNull null
            val raw = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            val target = unwrapDuckDuckGo(raw)
            val clean = safeUrl(target) ?: return@mapNotNull null
            if (isSearchHost(clean)) return@mapNotNull null
            val snippet = result.selectFirst(".result__snippet")?.text().orEmpty()
            SearchHit(clean, anchor.text(), snippet, "DuckDuckGo")
        }
    }

    private suspend fun scanSearchHit(
        hit: SearchHit,
        channel: MediaChannel
    ): List<MirrorCandidate> = withContext(Dispatchers.IO) {
        val direct = candidateForMediaUrl(
            hit.url,
            null,
            channel,
            hit.url,
            "Прямая медиассылка из ${hit.engine}"
        )
        if (direct != null) return@withContext listOf(direct)

        val pageUrl = safeUrl(hit.url) ?: return@withContext emptyList()
        if (isSearchHost(pageUrl)) return@withContext emptyList()

        runCatching {
            val fetched = fetchPage(pageUrl) ?: return@runCatching emptyList()
            val document = Jsoup.parse(fetched, pageUrl)
            val pageContext = hit.title + " " + hit.snippet + " " +
                document.title() + " " + document.text().take(1800)
            if (!isRelevant(pageContext + " " + pageUrl, channel)) return@runCatching emptyList()
            extractMediaCandidates(
                fetched,
                document,
                pageUrl,
                channel,
                pageUrl,
                "Медиапоток найден через ${hit.engine}; прямая страница или Reader"
            )
        }.getOrDefault(emptyList())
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
            document.outerHtml(),
            document,
            feedUrl,
            channel,
            feedUrl,
            "Прямая медиассылка из настроенной ленты"
        ).forEach { found.putIfAbsent(it.url, it) }

        val linkedHits = mutableListOf<SearchHit>()
        document.select("item, entry").forEach { item ->
            val linkElement = item.selectFirst("link")
            val rawLink = linkElement?.attr("href")
                ?.takeIf { it.isNotBlank() }
                ?: linkElement?.text().orEmpty()
            val text = item.text()
            if (rawLink.isNotBlank() && isRelevant(text, channel)) {
                safeUrl(rawLink, feedUrl)?.let {
                    linkedHits += SearchHit(it, text.take(200), text.take(600), "настроенная лента")
                }
            }
        }
        document.select("a[href]").take(40).forEach { anchor ->
            val label = anchor.text()
            val rawLink = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            if (rawLink.isNotBlank() && isRelevant(label, channel)) {
                safeUrl(rawLink, feedUrl)?.let {
                    linkedHits += SearchHit(it, label.take(200), label, "настроенная лента")
                }
            }
        }

        linkedHits.distinctBy { it.url }.take(5).forEach { hit ->
            scanSearchHit(hit, channel).forEach { found.putIfAbsent(it.url, it) }
        }
        found.values.toList()
    }

    private fun fetchPage(pageUrl: String): String? {
        val direct = runCatching {
            Jsoup.connect(pageUrl)
                .userAgent(USER_AGENT)
                .timeout(9_000)
                .maxBodySize(2_000_000)
                .followRedirects(true)
                .ignoreHttpErrors(false)
                .get()
                .outerHtml()
        }.getOrNull()
        if (!direct.isNullOrBlank()) return direct

        return runCatching {
            Jsoup.connect("https://r.jina.ai/" + pageUrl)
                .userAgent(USER_AGENT)
                .timeout(18_000)
                .maxBodySize(2_500_000)
                .ignoreContentType(true)
                .ignoreHttpErrors(false)
                .get()
                .text()
        }.getOrNull()
    }

    private fun extractMediaCandidates(
        html: String,
        document: org.jsoup.nodes.Document,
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

        document.select("video[src], audio[src], source[src]").forEach { element ->
            add(element.absUrl("src").ifBlank { element.attr("src") }, element.attr("type"))
        }

        val normalizedHtml = html
            .replace("\\/", "/")
            .replace("\\u0026", "&")
        val mediaPattern = Regex(
            """https?://[^\s"'<>\\]+?\.(?:m3u8|mpd|mp3|aac|ogg|opus|m4a)(?:\?[^\s"'<>]*)?""",
            RegexOption.IGNORE_CASE
        )
        mediaPattern.findAll(normalizedHtml).take(MAX_MEDIA_URLS_PER_PAGE).forEach { match ->
            add(match.value.trimEnd('.', ',', ';', ')', ']', '}'))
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
        val path = uri.path.orEmpty().lowercase()
        val extension = path.substringAfterLast('.', "")
        val mime = mimeType.orEmpty().lowercase()

        val kind = when {
            mime.startsWith("audio/") || extension in AUDIO_EXTENSIONS -> StreamKind.RADIO
            extension in VIDEO_EXTENSIONS ||
                mime.startsWith("video/") ||
                mime.contains("mpegurl") ||
                mime.contains("dash+xml") -> StreamKind.TV
            else -> return null
        }

        return MirrorCandidate(
            channelId = channel.id,
            url = url,
            kind = kind,
            foundFrom = foundFrom,
            reason = "$reason. Тип: ${kind.label}; требуется проверка."
        )
    }

    private fun safeUrl(raw: String, baseUrl: String? = null): String? {
        val value = raw.trim()
            .replace("&amp;", "&")
            .replace("\\/", "/")
        if (value.isBlank()) return null

        val uri = runCatching {
            if (baseUrl != null) URI(baseUrl).resolve(value) else URI(value)
        }.getOrNull() ?: return null

        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        if (scheme !in setOf("http", "https") || host.isNullOrBlank() || uri.userInfo != null) return null
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return null
        if (isPrivateIpv4(host)) return null

        return runCatching { uri.normalize().toASCIIString().substringBefore("#") }.getOrNull()
    }

    private fun isPrivateIpv4(host: String): Boolean {
        if (!host.matches(Regex("""\d{1,3}(?:\.\d{1,3}){3}"""))) return false
        val octets = host.split('.').map { it.toIntOrNull() ?: return true }
        if (octets.any { it !in 0..255 }) return true
        return octets[0] == 0 ||
            octets[0] == 10 ||
            octets[0] == 127 ||
            (octets[0] == 169 && octets[1] == 254) ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168) ||
            octets[0] >= 224
    }

    private fun isSearchHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return true
        if (host == "news.google.com") return false
        return listOf(
            "bing.com", "duckduckgo.com", "google.com", "yandex.ru",
            "search.brave.com", "microsoft.com", "jina.ai"
        ).any { host == it || host.endsWith(".$it") }
    }

    private fun unwrapDuckDuckGo(raw: String): String {
        return runCatching {
            val uri = URI(raw)
            val host = uri.host.orEmpty().lowercase()
            if (!host.contains("duckduckgo.com")) return@runCatching raw
            val encoded = uri.rawQuery.orEmpty()
                .split("&")
                .firstOrNull { it.startsWith("uddg=") }
                ?.substringAfter("uddg=")
                ?: return@runCatching raw
            URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun shortError(error: Throwable): String =
        (error.localizedMessage ?: error.javaClass.simpleName).take(140)

    private companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36 MediaReceiver/0.2"
        const val MAX_RESULT_PAGES = 10
        const val MAX_LIVE_CHECKS = 24
        const val MAX_MEDIA_URLS_PER_PAGE = 40
        val AUDIO_EXTENSIONS = setOf("mp3", "aac", "ogg", "opus", "m4a")
        val VIDEO_EXTENSIONS = setOf("m3u8", "mpd")
    }
}
