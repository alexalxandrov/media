package ru.alexalxandrov.media.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaRepository(context: Context) {
    val database = MediaDatabase(context)

    suspend fun channels() = withContext(Dispatchers.IO) { database.allChannels() }
    suspend fun sources(channelId: String? = null) = withContext(Dispatchers.IO) { database.sources(channelId) }
    suspend fun candidates() = withContext(Dispatchers.IO) { database.allCandidates() }
    suspend fun feeds() = withContext(Dispatchers.IO) { database.allFeeds() }
    suspend fun cachedArticles(channelId: String? = null) = withContext(Dispatchers.IO) {
        database.allCachedArticles(channelId)
    }
    suspend fun saveCachedArticles(items: List<CachedArticle>) = withContext(Dispatchers.IO) {
        database.saveCachedArticles(items)
    }

    suspend fun saveSource(source: StreamSource) = withContext(Dispatchers.IO) {
        database.saveSource(source)
    }
    suspend fun deleteSource(id: String) = withContext(Dispatchers.IO) {
        database.deleteSource(id)
    }
    suspend fun moveSource(id: String, direction: Int) = withContext(Dispatchers.IO) {
        database.moveSource(id, direction)
    }
    suspend fun saveFeed(feed: DiscoveryFeed) = withContext(Dispatchers.IO) {
        database.saveFeed(feed)
    }
    suspend fun deleteFeed(id: String) = withContext(Dispatchers.IO) {
        database.deleteFeed(id)
    }
    suspend fun setFeedEnabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        database.updateFeedEnabled(id, enabled)
    }
    suspend fun acceptCandidate(id: String) = withContext(Dispatchers.IO) {
        database.acceptCandidate(id)
    }
    suspend fun rejectCandidate(id: String) = withContext(Dispatchers.IO) {
        database.rejectCandidate(id)
    }
}
