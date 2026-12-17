package ru.alexalxandrov.media.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import ru.alexalxandrov.media.data.MediaDatabase
import ru.alexalxandrov.media.network.CatalogSync
import ru.alexalxandrov.media.network.MirrorDiscovery
import ru.alexalxandrov.media.logging.AppLog

class MirrorDiscoveryWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        AppLog.initialize(applicationContext)
        AppLog.info("Фоновый поиск", "Запущено фоновое обновление каталога и поиск эфиров.")
        val database = MediaDatabase(applicationContext)
        val discovery = MirrorDiscovery(applicationContext)
        return try {
            CatalogSync.update(database)
            val channels = database.allChannels()
            val feeds = database.allFeeds()
            var added = 0

            channels.forEach { channel ->
                val report = discovery.scanChannel(
                    channel,
                    feeds.filter { it.enabled && it.channelId == channel.id }
                )
                report.candidates.forEach { candidate ->
                    if (database.addCandidate(candidate)) added++
                }
                AppLog.info("Фоновый поиск", "«" + channel.name + "»: страниц " + report.resultPagesVisited + ", кандидатов " + report.candidates.size + ".")
                Log.i(
                    TAG,
                    "Scan " + channel.id + ": requests=" + report.searchRequests +
                        ", pages=" + report.resultPagesVisited +
                        ", candidates=" + report.candidates.size +
                        ", errors=" + report.errors.size
                )
            }

            Log.i(TAG, "Background discovery completed; new candidates=" + added)
            AppLog.info("Фоновый поиск", "Фоновый поиск завершён. Новых кандидатов: " + added + ".")
            Result.success()
        } catch (error: Exception) {
            Log.e(TAG, "Background mirror discovery failed", error)
            AppLog.error("Фоновый поиск", "Ошибка фонового поиска: " + (error.localizedMessage ?: error.javaClass.simpleName))
            Result.retry()
        }
    }

    private companion object {
        const val TAG = "MediaDiscovery"
    }
}
