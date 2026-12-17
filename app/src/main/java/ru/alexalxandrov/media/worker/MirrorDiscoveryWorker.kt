package ru.alexalxandrov.media.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import ru.alexalxandrov.media.data.MediaDatabase
import ru.alexalxandrov.media.network.CatalogSync
import ru.alexalxandrov.media.network.MirrorDiscovery
import ru.alexalxandrov.media.network.NewsLibrarySync

class MirrorDiscoveryWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val database = MediaDatabase(applicationContext)
        val discovery = MirrorDiscovery()
        return try {
            CatalogSync.update(database)
            val channels = database.allChannels()
            val feeds = database.allFeeds()
            var added = 0
            var savedArticles = 0

            channels.forEach { channel ->
                val contentReport = NewsLibrarySync.syncChannel(channel)
                database.saveCachedArticles(contentReport.articles)
                savedArticles += contentReport.articles.size
                Log.i(
                    TAG,
                    "Text sync " + channel.id + ": articles=" + contentReport.articles.size +
                        ", feeds=" + contentReport.feedsChecked +
                        ", pages=" + contentReport.pagesRead +
                        ", reader=" + contentReport.usedReaderProxy
                )
                val report = discovery.scanChannel(
                    channel,
                    feeds.filter { it.enabled && it.channelId == channel.id }
                )
                report.candidates.forEach { candidate ->
                    if (database.addCandidate(candidate)) added++
                }
                Log.i(
                    TAG,
                    "Scan " + channel.id + ": requests=" + report.searchRequests +
                        ", pages=" + report.resultPagesVisited +
                        ", candidates=" + report.candidates.size +
                        ", errors=" + report.errors.size
                )
            }

            Log.i(TAG, "Background discovery completed; new candidates=" + added +
                ", cached articles=" + savedArticles)
            Result.success()
        } catch (error: Exception) {
            Log.e(TAG, "Background mirror discovery failed", error)
            Result.retry()
        }
    }

    private companion object {
        const val TAG = "MediaDiscovery"
    }
}
