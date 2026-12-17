package ru.alexalxandrov.media.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class MediaDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "media.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE channels (
                id TEXT PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL,
                website TEXT NOT NULL, allowed_hosts TEXT NOT NULL, enabled INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE sources (
                id TEXT PRIMARY KEY, channel_id TEXT NOT NULL, label TEXT NOT NULL,
                url TEXT NOT NULL, kind TEXT NOT NULL, priority INTEGER NOT NULL,
                enabled INTEGER NOT NULL, origin TEXT NOT NULL, status TEXT NOT NULL,
                last_checked_at INTEGER, last_error TEXT, mime_type TEXT,
                FOREIGN KEY(channel_id) REFERENCES channels(id)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX sources_channel_priority ON sources(channel_id, priority)")
        db.execSQL("CREATE UNIQUE INDEX sources_channel_url_kind ON sources(channel_id, url, kind)")
        db.execSQL("""
            CREATE TABLE discovery_feeds (
                id TEXT PRIMARY KEY, channel_id TEXT NOT NULL, url TEXT NOT NULL,
                enabled INTEGER NOT NULL, FOREIGN KEY(channel_id) REFERENCES channels(id)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE candidates (
                id TEXT PRIMARY KEY, channel_id TEXT NOT NULL, url TEXT NOT NULL,
                kind TEXT NOT NULL, found_from TEXT NOT NULL, reason TEXT NOT NULL,
                discovered_at INTEGER NOT NULL, FOREIGN KEY(channel_id) REFERENCES channels(id)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE cached_articles (
                id TEXT PRIMARY KEY,
                channel_id TEXT NOT NULL,
                title TEXT NOT NULL,
                summary TEXT NOT NULL,
                body TEXT NOT NULL,
                source_url TEXT NOT NULL,
                published_at INTEGER NOT NULL,
                cached_at INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX cached_articles_date ON cached_articles(published_at DESC)")
        seedChannels(db)
        seedBuiltInSources(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS cached_articles (
                    id TEXT PRIMARY KEY,
                    channel_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    body TEXT NOT NULL,
                    source_url TEXT NOT NULL,
                    published_at INTEGER NOT NULL,
                    cached_at INTEGER NOT NULL
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS cached_articles_date ON cached_articles(published_at DESC)")
        }
        if (oldVersion < 3) {
            db.execSQL("UPDATE channels SET enabled=CASE WHEN id IN ('tvrain','radiosvoboda') THEN 1 ELSE 0 END")
            seedBuiltInSources(db)
        }
    }

    private fun seedChannels(db: SQLiteDatabase) {
        val channels = listOf(
            MediaChannel("tvrain", "Дождь", "Русскоязычный телеканал и новостное медиа", "https://tvrain.tv/", listOf("tvrain.tv")),
            MediaChannel("radiosvoboda", "Радио Свобода", "Русскоязычное радио и редакция", "https://www.svoboda.org/", listOf("svoboda.org"))
        )
        channels.forEach { channel ->
            db.insertWithOnConflict("channels", null, channel.toValues(), SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    private fun seedBuiltInSources(db: SQLiteDatabase) {
        val defaults = listOf(
            StreamSource(
                channelId = "tvrain",
                label = "Дождь · основной HLS",
                url = "https://wl.tvrain.tv/transcode/ngrp:ses_all/playlist.m3u8",
                kind = StreamKind.TV,
                priority = 1,
                enabled = true,
                origin = SourceOrigin.BUILTIN
            ),
            StreamSource(
                channelId = "radiosvoboda",
                label = "Радио Свобода · HLS аудио",
                url = "https://rfe-ingest.akamaized.net/hls/live/2035254/axia04/playlist.m3u8",
                kind = StreamKind.RADIO,
                priority = 1,
                enabled = true,
                origin = SourceOrigin.BUILTIN
            )
        )
        defaults.forEach { source ->
            db.insertWithOnConflict("sources", null, source.toValues(), SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    @Synchronized
    fun allChannels(): List<MediaChannel> = readableDatabase.rawQuery(
        "SELECT * FROM channels WHERE enabled=1 ORDER BY name COLLATE NOCASE", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toChannel()) } }

    @Synchronized
    fun channel(id: String): MediaChannel? = readableDatabase.query(
        "channels", null, "id=?", arrayOf(id), null, null, null
    ).use { if (it.moveToFirst()) it.toChannel() else null }

    @Synchronized
    fun sources(channelId: String? = null): List<StreamSource> {
        val sql = if (channelId == null) {
            "SELECT * FROM sources ORDER BY channel_id, priority, label"
        } else {
            "SELECT * FROM sources WHERE channel_id=? ORDER BY priority, label"
        }
        val args = if (channelId == null) null else arrayOf(channelId)
        return readableDatabase.rawQuery(sql, args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toSource()) }
        }
    }

    @Synchronized
    fun source(id: String): StreamSource? = readableDatabase.query(
        "sources", null, "id=?", arrayOf(id), null, null, null
    ).use { if (it.moveToFirst()) it.toSource() else null }

    @Synchronized
    fun saveSource(source: StreamSource) {
        writableDatabase.insertWithOnConflict(
            "sources", null, source.toValues(), SQLiteDatabase.CONFLICT_REPLACE
        )
        normalizePriorities(source.channelId)
    }

    @Synchronized
    fun deleteSource(id: String) {
        val item = source(id) ?: return
        writableDatabase.delete("sources", "id=?", arrayOf(id))
        normalizePriorities(item.channelId)
    }

    @Synchronized
    fun moveSource(id: String, direction: Int) {
        val item = source(id) ?: return
        val list = sources(item.channelId).toMutableList()
        val from = list.indexOfFirst { it.id == id }
        val to = (from + direction).coerceIn(0, list.lastIndex)
        if (from < 0 || from == to) return
        val moved = list.removeAt(from)
        list.add(to, moved)
        list.forEachIndexed { index, source ->
            val values = ContentValues().apply { put("priority", index + 1) }
            writableDatabase.update("sources", values, "id=?", arrayOf(source.id))
        }
    }

    private fun normalizePriorities(channelId: String) {
        sources(channelId).forEachIndexed { index, source ->
            val values = ContentValues().apply { put("priority", index + 1) }
            writableDatabase.update("sources", values, "id=?", arrayOf(source.id))
        }
    }

    @Synchronized
    fun allFeeds(): List<DiscoveryFeed> = readableDatabase.rawQuery(
        "SELECT discovery_feeds.* FROM discovery_feeds INNER JOIN channels ON channels.id=discovery_feeds.channel_id WHERE channels.enabled=1 ORDER BY channel_id", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toFeed()) } }

    @Synchronized
    fun saveFeed(feed: DiscoveryFeed) {
        writableDatabase.insertWithOnConflict(
            "discovery_feeds", null, feed.toValues(), SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun deleteFeed(id: String) {
        writableDatabase.delete("discovery_feeds", "id=?", arrayOf(id))
    }

    @Synchronized
    fun updateFeedEnabled(id: String, enabled: Boolean) {
        val values = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        writableDatabase.update("discovery_feeds", values, "id=?", arrayOf(id))
    }

    @Synchronized
    fun allCandidates(): List<MirrorCandidate> = readableDatabase.rawQuery(
        "SELECT candidates.* FROM candidates INNER JOIN channels ON channels.id=candidates.channel_id WHERE channels.enabled=1 ORDER BY discovered_at DESC", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toCandidate()) } }

    @Synchronized
    fun addCandidate(candidate: MirrorCandidate): Boolean {
        val duplicateSource = readableDatabase.rawQuery(
            "SELECT 1 FROM sources WHERE channel_id=? AND url=? LIMIT 1",
            arrayOf(candidate.channelId, candidate.url)
        ).use { it.moveToFirst() }
        if (duplicateSource) return false
        val duplicateCandidate = readableDatabase.rawQuery(
            "SELECT 1 FROM candidates WHERE channel_id=? AND url=? LIMIT 1",
            arrayOf(candidate.channelId, candidate.url)
        ).use { it.moveToFirst() }
        if (duplicateCandidate) return false
        writableDatabase.insertWithOnConflict(
            "candidates", null, candidate.toValues(), SQLiteDatabase.CONFLICT_IGNORE
        )
        return true
    }

    @Synchronized
    fun acceptCandidate(id: String) {
        val candidate = allCandidates().firstOrNull { it.id == id } ?: return
        if (sources(candidate.channelId).any {
                it.url == candidate.url && it.kind == candidate.kind
            }) {
            writableDatabase.delete("candidates", "id=?", arrayOf(id))
            return
        }
        val nextPriority = (sources(candidate.channelId).maxOfOrNull { it.priority } ?: 0) + 1
        saveSource(
            StreamSource(
                channelId = candidate.channelId,
                label = "Предложенное зеркало",
                url = candidate.url,
                kind = candidate.kind,
                priority = nextPriority,
                origin = SourceOrigin.DISCOVERED
            )
        )
        writableDatabase.delete("candidates", "id=?", arrayOf(id))
    }

    @Synchronized
    fun rejectCandidate(id: String) {
        writableDatabase.delete("candidates", "id=?", arrayOf(id))
    }

    @Synchronized
    fun saveCachedArticles(items: List<CachedArticle>) {
        val database = writableDatabase
        database.beginTransaction()
        try {
            items.forEach { item ->
                database.insertWithOnConflict(
                    "cached_articles",
                    null,
                    item.toValues(),
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            }
            database.execSQL("""
                DELETE FROM cached_articles
                WHERE id NOT IN (
                    SELECT id FROM cached_articles
                    ORDER BY published_at DESC, cached_at DESC
                    LIMIT 350
                )
            """.trimIndent())
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    @Synchronized
    fun allCachedArticles(channelId: String? = null): List<CachedArticle> {
        val sql = if (channelId == null) {
            "SELECT * FROM cached_articles ORDER BY published_at DESC, cached_at DESC LIMIT 350"
        } else {
            "SELECT * FROM cached_articles WHERE channel_id=? ORDER BY published_at DESC, cached_at DESC LIMIT 350"
        }
        val args = if (channelId == null) null else arrayOf(channelId)
        return readableDatabase.rawQuery(sql, args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toCachedArticle()) }
        }
    }

    @Synchronized
    fun deleteCachedArticle(id: String) {
        writableDatabase.delete("cached_articles", "id=?", arrayOf(id))
    }

    private fun CachedArticle.toValues() = ContentValues().apply {
        put("id", id)
        put("channel_id", channelId)
        put("title", title)
        put("summary", summary)
        put("body", body)
        put("source_url", sourceUrl)
        put("published_at", publishedAt)
        put("cached_at", cachedAt)
    }

    private fun android.database.Cursor.toCachedArticle() = CachedArticle(
        id = getString(getColumnIndexOrThrow("id")),
        channelId = getString(getColumnIndexOrThrow("channel_id")),
        title = getString(getColumnIndexOrThrow("title")),
        summary = getString(getColumnIndexOrThrow("summary")),
        body = getString(getColumnIndexOrThrow("body")),
        sourceUrl = getString(getColumnIndexOrThrow("source_url")),
        publishedAt = getLong(getColumnIndexOrThrow("published_at")),
        cachedAt = getLong(getColumnIndexOrThrow("cached_at"))
    )

    @Synchronized
    fun updateChannelEnabled(id: String, enabled: Boolean) {
        val values = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        writableDatabase.update("channels", values, "id=?", arrayOf(id))
    }

    private fun MediaChannel.toValues() = ContentValues().apply {
        put("id", id); put("name", name); put("description", description)
        put("website", website); put("allowed_hosts", allowedHosts.joinToString(","))
        put("enabled", if (enabled) 1 else 0)
    }

    private fun StreamSource.toValues() = ContentValues().apply {
        put("id", id); put("channel_id", channelId); put("label", label); put("url", url)
        put("kind", kind.name); put("priority", priority)
        put("enabled", if (enabled) 1 else 0); put("origin", origin.name)
        put("status", status.name); if (lastCheckedAt != null) put("last_checked_at", lastCheckedAt)
        put("last_error", lastError); put("mime_type", mimeType)
    }

    private fun DiscoveryFeed.toValues() = ContentValues().apply {
        put("id", id); put("channel_id", channelId); put("url", url)
        put("enabled", if (enabled) 1 else 0)
    }

    private fun MirrorCandidate.toValues() = ContentValues().apply {
        put("id", id); put("channel_id", channelId); put("url", url)
        put("kind", kind.name); put("found_from", foundFrom); put("reason", reason)
        put("discovered_at", discoveredAt)
    }

    private fun android.database.Cursor.toChannel() = MediaChannel(
        id = getString(getColumnIndexOrThrow("id")),
        name = getString(getColumnIndexOrThrow("name")),
        description = getString(getColumnIndexOrThrow("description")),
        website = getString(getColumnIndexOrThrow("website")),
        allowedHosts = getString(getColumnIndexOrThrow("allowed_hosts"))
            .split(",").map { it.trim() }.filter { it.isNotBlank() },
        enabled = getInt(getColumnIndexOrThrow("enabled")) == 1
    )

    private fun android.database.Cursor.toSource() = StreamSource(
        id = getString(getColumnIndexOrThrow("id")),
        channelId = getString(getColumnIndexOrThrow("channel_id")),
        label = getString(getColumnIndexOrThrow("label")),
        url = getString(getColumnIndexOrThrow("url")),
        kind = StreamKind.from(getString(getColumnIndexOrThrow("kind"))),
        priority = getInt(getColumnIndexOrThrow("priority")),
        enabled = getInt(getColumnIndexOrThrow("enabled")) == 1,
        origin = SourceOrigin.from(getString(getColumnIndexOrThrow("origin"))),
        status = SourceStatus.from(getString(getColumnIndexOrThrow("status"))),
        lastCheckedAt = getColumnIndex("last_checked_at").let { if (isNull(it)) null else getLong(it) },
        lastError = getString(getColumnIndexOrThrow("last_error")),
        mimeType = getString(getColumnIndexOrThrow("mime_type"))
    )

    private fun android.database.Cursor.toFeed() = DiscoveryFeed(
        id = getString(getColumnIndexOrThrow("id")),
        channelId = getString(getColumnIndexOrThrow("channel_id")),
        url = getString(getColumnIndexOrThrow("url")),
        enabled = getInt(getColumnIndexOrThrow("enabled")) == 1
    )

    private fun android.database.Cursor.toCandidate() = MirrorCandidate(
        id = getString(getColumnIndexOrThrow("id")),
        channelId = getString(getColumnIndexOrThrow("channel_id")),
        url = getString(getColumnIndexOrThrow("url")),
        kind = StreamKind.from(getString(getColumnIndexOrThrow("kind"))),
        foundFrom = getString(getColumnIndexOrThrow("found_from")),
        reason = getString(getColumnIndexOrThrow("reason")),
        discoveredAt = getLong(getColumnIndexOrThrow("discovered_at"))
    )
}
