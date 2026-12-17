package ru.alexalxandrov.media.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import ru.alexalxandrov.media.data.MediaDatabase
import ru.alexalxandrov.media.network.CatalogSync
import ru.alexalxandrov.media.network.MirrorDiscovery

class MirrorDiscoveryWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val database = MediaDatabase(applicationContext)
        val discovery = MirrorDiscovery()
        return try {
            CatalogSync.update(database)
            database.allFeeds().filter { it.enabled }.forEach { feed ->
                val channel = database.channel(feed.channelId) ?: return@forEach
                discovery.scan(feed, channel).forEach { candidate -> database.addCandidate(candidate) }
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
