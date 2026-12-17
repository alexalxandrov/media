package ru.alexalxandrov.media.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import ru.alexalxandrov.media.data.CachedArticle
import ru.alexalxandrov.media.data.MediaChannel
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import java.util.TimeZone

data class ContentSyncReport(
    val articles: List<CachedArticle>,
    val feedsChecked: Int,
    val pagesRead: Int,
    val usedReaderProxy: Int,
    val errors: List<String>
)

object NewsLibrarySync {
    private data class RemoteEntry(
        val title: String,
        val url: String,
        val summary: String,
        val body: String,
        val publishedAt: Long
    )

    private data class FetchResult(
        val text: String,
        val finalUrl: String,
        val viaReader: Boolean
    )

    private data class ArticleFetch(val entry: RemoteEntry, val viaReader: Boolean)

    private val sourcePages = mapOf(
        "tvrain" to listOf("https://tvrain.tv/", "https://tvrain.tv/live/"),
        "currenttime" to listOf("https://www.currenttime.tv/", "https://www.currenttime.tv/rssfeeds", "https://www.currenttime.tv/p/6018.html"),
        "radiosvoboda" to listOf(
            "https://www.svoboda.org/rssfeeds",
            "https://www.svoboda.org/podcasts",
            "https://www.svoboda.org/"
        ),
        "dwru" to listOf("https://amp.dw.com/ru/", "https://www.dw.com/ru/", "https://pepurl.com/p/4wRuE"),
        "rtvi" to listOf("https://rtvi.com/"),
        "belsat" to listOf("https://belsat.eu/ru/")
    )

    // This feed URL is linked by the official Radio Svoboda RSS subscription page.
    private val directFeeds = mapOf(
        "currenttime" to listOf("https://www.currenttime.tv/api/zgbip_l-vomx-tpe-v_py"),
        "dwru" to listOf("https://rss.dw.com/xml/rss-ru-rus"),
        "radiosvoboda" to listOf(
            "https://www.svoboda.org/api/z-pqpil-vomx-tper-ipp",
            "https://www.svoboda.org/api/zmrpmyl-vomx-tpeyt_mv",
            "https://www.svoboda.org/api/zjyr_pl-vomx-tpebri_p"
        )
    )

    suspend fun syncChannel(channel: MediaChannel): ContentSyncReport = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        val articles = linkedMapOf<String, CachedArticle>()
        var feedsChecked = 0
        var pagesRead = 0
        var readerCalls = 0
        val candidateFeeds = linkedSetOf<String>()
        candidateFeeds += directFeeds[channel.id].orEmpty()

        sourcePages[channel.id].orEmpty().forEach { pageUrl ->
            feedsChecked++
            val fetched = fetchText(pageUrl)
            if (fetched == null) {
                errors += "${channel.name}: не удалось получить ${hostOf(pageUrl)}"
                return@forEach
            }
            if (fetched.viaReader) readerCalls++

            val document = Jsoup.parse(fetched.text, fetched.finalUrl)
            discoverFeedLinks(document, fetched.finalUrl).forEach { candidateFeeds += it }
            val feedItems = parseFeed(fetched.text, fetched.finalUrl)
            feedItems.forEach { entry -> articles.putIfAbsent(articleId(entry.url), entry.toCached(channel.id)) }

            if (feedItems.isEmpty()) {
                discoverArticleLinks(document, fetched.finalUrl, channel)
                    .take(MAX_ARTICLES_PER_CHANNEL)
                    .forEach { articleUrl ->
                        val item = fetchArticle(articleUrl)
                        pagesRead++
                        if (item != null) {
                            if (item.viaReader) readerCalls++
                            articles.putIfAbsent(articleId(item.entry.url), item.entry.toCached(channel.id))
                        }
                    }
            } else {
                feedItems.take(MAX_ARTICLES_PER_CHANNEL).forEach { entry ->
                    if (entry.body.length < MIN_BODY_CHARS) {
                        val article = fetchArticle(entry.url)
                        pagesRead++
                        if (article != null) {
                            if (article.viaReader) readerCalls++
                            val richer = article.entry.copy(
                                title = entry.title.ifBlank { article.entry.title },
                                summary = entry.summary.ifBlank { article.entry.summary },
                                publishedAt = if (entry.publishedAt > 0) entry.publishedAt else article.entry.publishedAt
                            )
                            articles[articleId(entry.url)] = richer.toCached(channel.id)
                        }
                    }
                }
            }
        }

        candidateFeeds.take(MAX_FEEDS_PER_CHANNEL).forEach { feedUrl ->
            feedsChecked++
            val fetched = fetchText(feedUrl)
            if (fetched == null) {
                errors += "${channel.name}: RSS недоступен (${hostOf(feedUrl)})"
                return@forEach
            }
            if (fetched.viaReader) readerCalls++
            parseFeed(fetched.text, fetched.finalUrl).take(MAX_ARTICLES_PER_CHANNEL).forEach { entry ->
                var finalEntry = entry
                if (entry.body.length < MIN_BODY_CHARS) {
                    val article = fetchArticle(entry.url)
                    pagesRead++
                    if (article != null) {
                        if (article.viaReader) readerCalls++
                        finalEntry = article.entry.copy(
                            title = entry.title.ifBlank { article.entry.title },
                            summary = entry.summary.ifBlank { article.entry.summary },
                            publishedAt = if (entry.publishedAt > 0) entry.publishedAt else article.entry.publishedAt
                        )
                    }
                }
                articles.putIfAbsent(articleId(finalEntry.url), finalEntry.toCached(channel.id))
            }
        }

        // Last-resort text route: search public article pages, not only media streams.
        if (articles.size < MIN_ARTICLES_FOR_CHANNEL) {
            val query = "site:${searchDomain(channel)} ${channel.name} новости последние"
            val searchLinks = searchText(query)
            if (searchLinks != null) {
                readerCalls++
                searchLinks.distinct().take(5).forEach { url ->
                    if (!articles.containsKey(articleId(url))) {
                        val article = fetchArticle(url)
                        pagesRead++
                        if (article != null) {
                            if (article.viaReader) readerCalls++
                            articles.putIfAbsent(articleId(url), article.entry.toCached(channel.id))
                        }
                    }
                }
            } else {
                errors += "${channel.name}: резервный поиск текста недоступен"
            }
        }

        ContentSyncReport(
            articles = articles.values.sortedByDescending { it.publishedAt }.take(MAX_ARTICLES_PER_CHANNEL),
            feedsChecked = feedsChecked,
            pagesRead = pagesRead,
            usedReaderProxy = readerCalls,
            errors = errors.take(8)
        )
    }

    private fun discoverFeedLinks(document: org.jsoup.nodes.Document, baseUrl: String): List<String> {
        val links = linkedSetOf<String>()
        document.select("link[rel~=alternate][type*=rss], link[rel~=alternate][type*=atom], link[rel~=alternate][type*=xml]").forEach {
            resolveUrl(baseUrl, it.attr("href"))?.let(links::add)
        }
        document.select("a[href]").take(300).forEach { anchor ->
            val href = anchor.attr("href")
            val label = (anchor.text() + " " + href).lowercase()
            if (label.contains("rss") || label.contains("atom") || label.contains("feed") || label.contains("подпис")) {
                resolveUrl(baseUrl, href)?.let(links::add)
            }
        }
        val markdownLinks = Regex("""\[([^\]]{1,100})\]\((https?://[^)]+)\)""")
        markdownLinks.findAll(document.text()).forEach { match ->
            val label = match.groupValues[1].lowercase()
            val url = match.groupValues[2]
            if (label.contains("rss") || label.contains("подпис") || url.contains("/api/") ||
                url.contains("rss", ignoreCase = true) || url.contains("feed", ignoreCase = true)
            ) {
                resolveUrl(baseUrl, url)?.let(links::add)
            }
        }
        return links.toList()
    }

    private fun discoverArticleLinks(
        document: org.jsoup.nodes.Document,
        baseUrl: String,
        channel: MediaChannel
    ): List<String> {
        val baseHost = hostOf(baseUrl)
        val matches = linkedSetOf<String>()
        document.select("article a[href], main a[href], a[href]").take(450).forEach { anchor ->
            val title = anchor.text().replace(Regex("\\s+"), " ").trim()
            if (title.length < 24) return@forEach
            val url = resolveUrl(baseUrl, anchor.attr("href")) ?: return@forEach
            val host = hostOf(url)
            if (!hostMatches(host, channel.allowedHosts) && host != baseHost) return@forEach
            val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
            if (path.contains("/news/") || path.contains("/a/") || path.contains("/story/") ||
                path.contains("/article/") || path.contains("/novosti/") || path.contains("/ru/")
            ) {
                matches += url
            }
        }
        return matches.toList()
    }

    private fun parseFeed(raw: String, baseUrl: String): List<RemoteEntry> {
        val document = Jsoup.parse(raw, baseUrl, Parser.xmlParser())
        val nodes = document.select("item, entry")
        if (nodes.isEmpty()) return parseMarkdownFeed(raw, baseUrl)

        return nodes.mapNotNull { item ->
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            val linkNode = item.selectFirst("link")
            val rawLink = linkNode?.attr("href")?.takeIf { it.isNotBlank() }
                ?: linkNode?.text()?.trim().orEmpty()
            val url = resolveUrl(baseUrl, rawLink) ?: return@mapNotNull null
            val summaryHtml = item.selectFirst("description, summary, content, content\\:encoded")?.html()
                .orEmpty()
            val summary = cleanHtml(summaryHtml).take(MAX_SUMMARY_CHARS)
            val body = cleanHtml(summaryHtml).take(MAX_BODY_CHARS)
            val published = item.selectFirst("pubDate, published, updated, dc\\:date")?.text()
                ?.let(::parseDate) ?: 0L
            if (title.isBlank()) return@mapNotNull null
            RemoteEntry(title, url, summary, body, published)
        }
    }

    private fun parseMarkdownFeed(raw: String, baseUrl: String): List<RemoteEntry> {
        val matches = Regex("""\[([^\]]{12,240})\]\((https?://[^)]+)\)""").findAll(raw).toList()
        return matches.mapIndexedNotNull { index, match ->
            val title = match.groupValues[1].replace(Regex("\\s+"), " ").trim()
            val url = resolveUrl(baseUrl, match.groupValues[2]) ?: return@mapIndexedNotNull null
            if (title.length < 18 || title.contains("подписаться", true) ||
                title.contains("rss", true) || title.contains("скачать", true)
            ) return@mapIndexedNotNull null
            val start = match.range.last + 1
            val end = matches.getOrNull(index + 1)?.range?.first ?: raw.length
            val summary = raw.substring(start, end).replace(Regex("\\s+"), " ").trim()
                .take(MAX_SUMMARY_CHARS)
            RemoteEntry(
                title = title,
                url = url,
                summary = summary,
                body = summary,
                publishedAt = System.currentTimeMillis()
            )
        }.distinctBy { it.url }
    }

    private fun fetchArticle(articleUrl: String): ArticleFetch? {
        val fetched = fetchText(articleUrl) ?: return null
        val document = Jsoup.parse(fetched.text, fetched.finalUrl)
        val title = document.selectFirst("meta[property=og:title]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("h1")?.text()?.takeIf { it.isNotBlank() }
            ?: document.title().trim()
        val description = document.selectFirst("meta[name=description], meta[property=og:description]")
            ?.attr("content").orEmpty()
        val article = document.selectFirst("article, main, [itemprop=articleBody]")
        val body = if (article != null) {
            val paragraphs = article.select("p").eachText().filter { it.isNotBlank() }
            if (paragraphs.isNotEmpty()) paragraphs.joinToString("\n\n")
            else article.wholeText()
        } else {
            document.body()?.wholeText().orEmpty()
        }
        val cleanBody = cleanBodyText(body).take(MAX_BODY_CHARS)
        val cleanSummary = cleanText(description).ifBlank { cleanBody.take(MAX_SUMMARY_CHARS) }
        if (title.isBlank() || cleanBody.length < MIN_ARTICLE_CHARS) return null

        val date = document.selectFirst("meta[property=article:published_time], time[datetime]")
            ?.let { it.attr("content").ifBlank { it.attr("datetime") } }
            ?.let(::parseDate) ?: System.currentTimeMillis()
        return ArticleFetch(
            RemoteEntry(title, fetched.finalUrl, cleanSummary, cleanBody, date),
            fetched.viaReader
        )
    }

    private fun fetchText(address: String): FetchResult? {
        val safe = resolveUrl(address, address) ?: return null
        directFetch(safe)?.let { return FetchResult(it, safe, false) }
        val readerUrl = "https://r.jina.ai/$safe"
        val reader = directFetch(readerUrl) ?: return null
        return FetchResult(reader, safe, true)
    }

    private fun directFetch(address: String): String? = runCatching {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 7_000
        connection.readTimeout = 12_000
        connection.instanceFollowRedirects = true
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty(
            "Accept",
            "application/rss+xml, application/atom+xml, application/xml, text/html, text/plain, */*"
        )
        try {
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader().use { it.readText().take(MAX_DOWNLOAD_CHARS) }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun searchText(query: String): List<String>? {
        val discovered = linkedSetOf<String>()
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())

        val searchEndpoints = listOf(
            "https://news.google.com/rss/search?q=" + encoded + "&hl=ru&gl=RU&ceid=RU:ru",
            "https://www.bing.com/search?format=rss&q=" + encoded,
            "https://s.jina.ai/" + encoded
        )
        searchEndpoints.forEach { address ->
            val raw = directFetch(address) ?: return@forEach
            val entries = parseFeed(raw, address)
            entries.forEach { entry ->
                if (isPublicWebUrl(entry.url) && !hostOf(entry.url).contains("jina.ai")) {
                    discovered += entry.url
                }
            }
            Regex("""https?://[^\s<>()]+""", RegexOption.IGNORE_CASE)
                .findAll(raw)
                .map { it.value.trimEnd('.', ',', ';', ':', ')', ']', '"') }
                .filter { isPublicWebUrl(it) && !hostOf(it).contains("jina.ai") }
                .forEach(discovered::add)
            if (discovered.size >= 8) return@forEach
        }
        return discovered.toList().takeIf { it.isNotEmpty() }
    }

    private fun RemoteEntry.toCached(channelId: String): CachedArticle {
        val safeBody = cleanBodyText(body).ifBlank { summary }.take(MAX_BODY_CHARS)
        val safeSummary = cleanText(summary).ifBlank { safeBody.take(MAX_SUMMARY_CHARS) }.take(MAX_SUMMARY_CHARS)
        return CachedArticle(
            id = articleId(url),
            channelId = channelId,
            title = cleanText(title).take(300),
            summary = safeSummary,
            body = safeBody,
            sourceUrl = url,
            publishedAt = publishedAt.takeIf { it > 0 } ?: System.currentTimeMillis()
        )
    }

    private fun resolveUrl(base: String, value: String): String? {
        if (value.isBlank()) return null
        return runCatching {
            val resolved = URI(base).resolve(value.trim())
            if (resolved.scheme !in setOf("http", "https") || resolved.host.isNullOrBlank() || resolved.userInfo != null) {
                return@runCatching null
            }
            if (!isPublicWebUrl(resolved.toString())) return@runCatching null
            resolved.normalize().toASCIIString().substringBefore("#")
        }.getOrNull()
    }

    private fun isPublicWebUrl(value: String): Boolean {
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (uri.scheme !in setOf("http", "https") || uri.userInfo != null) return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return false
        if (host.matches(Regex("""\d{1,3}(?:\.\d{1,3}){3}"""))) {
            val octets = host.split(".").map { it.toIntOrNull() ?: return false }
            if (octets.size != 4 || octets.any { it !in 0..255 }) return false
            if (octets[0] == 10 || octets[0] == 127 || octets[0] == 0 ||
                (octets[0] == 192 && octets[1] == 168) ||
                (octets[0] == 172 && octets[1] in 16..31) ||
                (octets[0] == 169 && octets[1] == 254) || octets[0] >= 224
            ) return false
        }
        return true
    }

    private fun hostMatches(host: String, allowed: List<String>): Boolean =
        allowed.any { host == it || host.endsWith(".$it") }

    private fun hostOf(address: String): String =
        runCatching { URI(address).host.orEmpty().lowercase() }.getOrDefault("")

    private fun searchDomain(channel: MediaChannel): String =
        channel.allowedHosts.firstOrNull().orEmpty().ifBlank { channel.website }

    private fun articleId(url: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun cleanHtml(value: String): String = cleanBodyText(Jsoup.parse(value).text())

    private fun cleanBodyText(value: String): String =
        value.replace("\r", "\n")
            .split(Regex("\\n+"))
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")

    private fun cleanText(value: String): String =
        value.replace(Regex("\\s+"), " ").trim()

    private fun parseDate(value: String): Long? {
        val text = value.trim()
        if (text.isBlank()) return null
        return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching {
                SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }.parse(text)?.time
            }.getOrNull()
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36 MediaReceiver/0.3"
    private const val MAX_DOWNLOAD_CHARS = 1_500_000
    private const val MAX_BODY_CHARS = 90_000
    private const val MAX_SUMMARY_CHARS = 1_400
    private const val MAX_ARTICLES_PER_CHANNEL = 12
    private const val MAX_FEEDS_PER_CHANNEL = 8
    private const val MIN_BODY_CHARS = 1_400
    private const val MIN_ARTICLE_CHARS = 350
    private const val MIN_ARTICLES_FOR_CHANNEL = 4
}
