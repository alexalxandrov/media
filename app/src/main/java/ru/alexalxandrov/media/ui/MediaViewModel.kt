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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ru.alexalxandrov.media.data.DiscoveryFeed
import ru.alexalxandrov.media.data.MediaChannel
import ru.alexalxandrov.media.data.MediaRepository
import ru.alexalxandrov.media.data.MirrorCandidate
import ru.alexalxandrov.media.data.SourceOrigin
import ru.alexalxandrov.media.data.StreamKind
import ru.alexalxandrov.media.data.StreamSource
import ru.alexalxandrov.media.network.CatalogSync
import ru.alexalxandrov.media.network.MirrorDiscovery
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
            val finder = MirrorDiscovery()
            val channelMap = repository.channels().associateBy { it.id }
            val feedsToScan = repository.feeds().filter { it.enabled && (channelId == null || it.channelId == channelId) }
            var found = 0
            feedsToScan.forEach { feed ->
                val channel = channelMap[feed.channelId] ?: return@forEach
                finder.scan(feed, channel).forEach { candidate ->
                    if (database.addCandidate(candidate)) found++
                }
            }
            _busy.value = false
            _message.value = "Поиск завершён. Новых кандидатов: $found"
            refresh()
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
