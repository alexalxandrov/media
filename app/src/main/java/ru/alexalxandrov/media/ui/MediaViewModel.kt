package ru.alexalxandrov.media.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ExistingWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import ru.alexalxandrov.media.data.CachedArticle
import ru.alexalxandrov.media.data.DiscoveryFeed
import ru.alexalxandrov.media.data.MediaChannel
import ru.alexalxandrov.media.data.MediaRepository
import ru.alexalxandrov.media.data.MirrorCandidate
import ru.alexalxandrov.media.data.SourceOrigin
import ru.alexalxandrov.media.data.StreamKind
import ru.alexalxandrov.media.data.StreamSource
import ru.alexalxandrov.media.network.CatalogSync
import ru.alexalxandrov.media.network.MirrorDiscovery
import ru.alexalxandrov.media.network.NewsLibrarySync
import ru.alexalxandrov.media.network.SourceProbe
import ru.alexalxandrov.media.worker.MirrorDiscoveryWorker
import java.util.concurrent.TimeUnit

class MediaViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MediaRepository(application)
    private val database = repository.database

    private val _channels = MutableStateFlow(emptyList<MediaChannel>())
    val channels: StateFlow<List<MediaChannel>> = _channels
    private val _sources = MutableStateFlow(emptyList<StreamSource>())
    val sources: StateFlow<List<StreamSource>> = _sources
    private val _feeds = MutableStateFlow(emptyList<DiscoveryFeed>())
    val feeds: StateFlow<List<DiscoveryFeed>> = _feeds
    private val _candidates = MutableStateFlow(emptyList<MirrorCandidate>())
    val candidates: StateFlow<List<MirrorCandidate>> = _candidates
    private val _articles = MutableStateFlow(emptyList<CachedArticle>())
    val articles: StateFlow<List<CachedArticle>> = _articles
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    init {
        refresh()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<MirrorDiscoveryWorker>(12, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(application).apply {
            enqueueUniqueWork(
                "mirror-discovery-initial",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<MirrorDiscoveryWorker>()
                    .setConstraints(constraints)
                    .build()
            )
            enqueueUniquePeriodicWork(
                "mirror-discovery", ExistingPeriodicWorkPolicy.KEEP, request
            )
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _channels.value = repository.channels()
            _sources.value = repository.sources()
            _feeds.value = repository.feeds()
            _candidates.value = repository.candidates()
            _articles.value = repository.cachedArticles()
        }
    }

    fun addSource(channel: MediaChannel, label: String, url: String, kind: StreamKind) {
        val parsed = Uri.parse(url.trim())
        if (label.isBlank() || parsed.host.isNullOrBlank() || parsed.scheme !in listOf("http", "https") || parsed.userInfo != null) {
            _message.value = "Укажи корректный HTTP(S) адрес без логина и пароля"
            return
        }
        viewModelScope.launch {
            val next = (_sources.value.filter { it.channelId == channel.id }.maxOfOrNull { it.priority } ?: 0) + 1
            repository.saveSource(
                StreamSource(
                    channelId = channel.id, label = label.trim(), url = url.trim(),
                    kind = kind, priority = next, origin = SourceOrigin.MANUAL
                )
            )
            _message.value = "Источник добавлен"
            refresh()
        }
    }

    fun saveEditedSource(source: StreamSource, label: String, url: String, kind: StreamKind) {
        val parsed = Uri.parse(url.trim())
        if (label.isBlank() || parsed.host.isNullOrBlank() || parsed.scheme !in listOf("http", "https") || parsed.userInfo != null) {
            _message.value = "Некорректный HTTP(S) адрес"
            return
        }
        viewModelScope.launch {
            repository.saveSource(source.copy(label = label.trim(), url = url.trim(), kind = kind))
            _message.value = "Изменения сохранены"
            refresh()
        }
    }

    fun toggleSource(source: StreamSource, enabled: Boolean) {
        viewModelScope.launch {
            repository.saveSource(source.copy(enabled = enabled))
            refresh()
        }
    }

    fun deleteSource(source: StreamSource) {
        viewModelScope.launch {
            repository.deleteSource(source.id)
            refresh()
        }
    }

    fun moveSource(source: StreamSource, direction: Int) {
        viewModelScope.launch {
            repository.moveSource(source.id, direction)
            refresh()
        }
    }

    fun addFeed(channelId: String, url: String) {
        val parsed = Uri.parse(url.trim())
        if (parsed.host.isNullOrBlank() || parsed.scheme !in listOf("http", "https") || parsed.userInfo != null) {
            _message.value = "Адрес ленты должен начинаться с http:// или https://"
            return
        }
        viewModelScope.launch {
            repository.saveFeed(DiscoveryFeed(channelId = channelId, url = url.trim()))
            _message.value = "Источник поиска добавлен"
            refresh()
        }
    }

    fun deleteFeed(feed: DiscoveryFeed) {
        viewModelScope.launch {
            repository.deleteFeed(feed.id)
            refresh()
        }
    }

    fun toggleFeed(feed: DiscoveryFeed, enabled: Boolean) {
        viewModelScope.launch {
            repository.setFeedEnabled(feed.id, enabled)
            refresh()
        }
    }

    fun probe(source: StreamSource) {
        viewModelScope.launch {
            _busy.value = true
            val result = SourceProbe.check(source.url)
            repository.saveSource(
                source.copy(
                    status = result.status,
                    lastCheckedAt = System.currentTimeMillis(),
                    lastError = result.message,
                    mimeType = result.contentType
                )
            )
            _busy.value = false
            _message.value = "${source.label}: ${result.status.label} · ${result.elapsedMs} мс"
            refresh()
        }
    }

    fun probeAll(channelId: String? = null) {
        viewModelScope.launch {
            _busy.value = true
            repository.sources(channelId).filter { it.enabled }.forEach { source ->
                val result = SourceProbe.check(source.url)
                repository.saveSource(
                    source.copy(
                        status = result.status,
                        lastCheckedAt = System.currentTimeMillis(),
                        lastError = result.message,
                        mimeType = result.contentType
                    )
                )
            }
            _busy.value = false
            _message.value = "Проверка источников завершена"
            refresh()
        }
    }

    fun scanMirrors(channelId: String? = null) {
        viewModelScope.launch {
            _busy.value = true
            try {
                val channelsToScan = repository.channels().filter {
                    channelId == null || it.id == channelId
                }
                val configuredFeeds = repository.feeds()
                val finder = MirrorDiscovery()
                var added = 0
                var requests = 0
                var pages = 0
                var feedsScanned = 0
                val errors = mutableListOf<String>()

                for (channel in channelsToScan) {
                    val report = finder.scanChannel(
                        channel,
                        configuredFeeds.filter { it.enabled && it.channelId == channel.id }
                    )
                    requests += report.searchRequests
                    pages += report.resultPagesVisited
                    feedsScanned += report.feedsScanned
                    errors += report.errors
                    added += withContext(Dispatchers.IO) {
                        report.candidates.count { database.addCandidate(it) }
                    }
                }

                _message.value = buildString {
                    append("Поиск завершён: новых кандидатов $added; поисковых запросов $requests; страниц проверено $pages; лент $feedsScanned.")
                    if (added == 0 && errors.isEmpty()) {
                        append(" Прямые HLS/DASH/аудиоссылки не обнаружены.")
                    }
                    if (errors.isNotEmpty()) {
                        append(" Ошибки: ")
                        append(errors.take(2).joinToString("; "))
                    }
                }
            } catch (error: Exception) {
                _message.value = "Ошибка поиска зеркал: " + (error.localizedMessage ?: error.javaClass.simpleName)
            } finally {
                _busy.value = false
                refresh()
            }
        }
    }

    fun syncContent(channelId: String? = null) {
        viewModelScope.launch {
            _busy.value = true
            try {
                val selected = repository.channels().filter {
                    channelId == null || it.id == channelId
                }
                var saved = 0
                var feeds = 0
                var pages = 0
                var proxy = 0
                val errors = mutableListOf<String>()
                for (channel in selected) {
                    val report = NewsLibrarySync.syncChannel(channel)
                    withContext(Dispatchers.IO) {
                        database.saveCachedArticles(report.articles)
                    }
                    saved += report.articles.size
                    feeds += report.feedsChecked
                    pages += report.pagesRead
                    proxy += report.usedReaderProxy
                    errors += report.errors
                }
                _message.value = buildString {
                    append("Материалы загружены: " + saved + "; лент/страниц проверено: " +
                        (feeds + pages) + "; через Reader: " + proxy + ".")
                    if (errors.isNotEmpty()) append(" Ошибки: " + errors.take(3).joinToString("; "))
                    append(" Тексты сохранены внутри приложения для чтения офлайн.")
                }
            } catch (error: Exception) {
                _message.value = "Загрузка текстов не удалась: " +
                    (error.localizedMessage ?: error.javaClass.simpleName)
            } finally {
                _busy.value = false
                refresh()
            }
        }
    }

    fun updateCatalog() {
        viewModelScope.launch {
            _busy.value = true
            val result = CatalogSync.update(database)
            _busy.value = false
            _message.value = result.error
                ?: "Общий каталог v${result.version}: новых кандидатов ${result.addedCandidates}"
            refresh()
        }
    }

    fun exportSourcesJson(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = withContext(Dispatchers.IO) {
                val items = JSONArray()
                database.sources().forEach { source ->
                    items.put(
                        JSONObject()
                            .put("channelId", source.channelId)
                            .put("label", source.label)
                            .put("url", source.url)
                            .put("kind", source.kind.name)
                            .put("priority", source.priority)
                    )
                }
                JSONObject()
                    .put("schemaVersion", 1)
                    .put("generatedAt", System.currentTimeMillis())
                    .put("sources", items)
                    .toString(2)
            }
            onReady(json)
        }
    }

    fun importSourcesJson(raw: String) {
        viewModelScope.launch {
            _busy.value = true
            val result = withContext(Dispatchers.IO) {
                try {
                    val root = JSONObject(raw)
                    require(root.optInt("schemaVersion", -1) == 1) {
                        "Неподдерживаемая схема файла"
                    }
                    val items = root.optJSONArray("sources")
                        ?: throw IllegalArgumentException("В файле нет массива sources")
                    val channelIds = database.allChannels().map { it.id }.toSet()
                    var added = 0
                    var skipped = 0

                    for (index in 0 until items.length()) {
                        val item = items.optJSONObject(index)
                        if (item == null) {
                            skipped++
                            continue
                        }

                        val channelId = item.optString("channelId")
                        val label = item.optString("label", "Импортированный источник")
                            .ifBlank { "Импортированный источник" }
                        val address = item.optString("url")
                        val kind = StreamKind.entries.firstOrNull {
                            it.name == item.optString("kind")
                        }
                        val uri = runCatching { URI(address) }.getOrNull()

                        if (
                            channelId !in channelIds ||
                            kind == null ||
                            uri == null ||
                            uri.scheme !in setOf("http", "https") ||
                            uri.host.isNullOrBlank() ||
                            uri.userInfo != null
                        ) {
                            skipped++
                            continue
                        }

                        val existing = database.sources(channelId)
                        if (existing.any { it.url == address && it.kind == kind }) {
                            skipped++
                            continue
                        }

                        val priority = (existing.maxOfOrNull { it.priority } ?: 0) + 1
                        database.saveSource(
                            StreamSource(
                                channelId = channelId,
                                label = label,
                                url = address,
                                kind = kind,
                                priority = priority,
                                enabled = false,
                                origin = SourceOrigin.MANUAL
                            )
                        )
                        added++
                    }
                    "Импорт завершён: добавлено $added, пропущено $skipped. Новые источники выключены до проверки."
                } catch (error: Exception) {
                    "Не удалось импортировать каталог: ${error.localizedMessage ?: "ошибка формата"}"
                }
            }
            _busy.value = false
            _message.value = result
            refresh()
        }
    }

    fun acceptCandidate(candidate: MirrorCandidate) {
        viewModelScope.launch {
            repository.acceptCandidate(candidate.id)
            _message.value = "Зеркало добавлено в каталог"
            refresh()
        }
    }

    fun rejectCandidate(candidate: MirrorCandidate) {
        viewModelScope.launch {
            repository.rejectCandidate(candidate.id)
            refresh()
        }
    }

    fun dismissMessage() { _message.value = null }
}
