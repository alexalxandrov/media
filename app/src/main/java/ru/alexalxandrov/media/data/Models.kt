package ru.alexalxandrov.media.data

import java.util.UUID

enum class StreamKind(val label: String) {
    TV("Телевидение"),
    RADIO("Радио"),
    TEXT("Текст / субтитры");

    companion object {
        fun from(value: String?): StreamKind =
            entries.firstOrNull { it.name == value } ?: TV
    }
}

enum class SourceStatus(val label: String) {
    UNKNOWN("Не проверен"),
    CHECKING("Проверяется"),
    ONLINE("Доступен"),
    PROTECTED("Требует авторизации"),
    OFFLINE("Недоступен");

    companion object {
        fun from(value: String?): SourceStatus =
            entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

enum class SourceOrigin {
    BUILTIN, MANUAL, DISCOVERED, REMOTE_CATALOG;

    companion object {
        fun from(value: String?): SourceOrigin =
            entries.firstOrNull { it.name == value } ?: MANUAL
    }
}

data class MediaChannel(
    val id: String,
    val name: String,
    val description: String,
    val website: String,
    val allowedHosts: List<String>,
    val enabled: Boolean = true
)

data class StreamSource(
    val id: String = UUID.randomUUID().toString(),
    val channelId: String,
    val label: String,
    val url: String,
    val kind: StreamKind,
    val priority: Int,
    val enabled: Boolean = true,
    val origin: SourceOrigin = SourceOrigin.MANUAL,
    val status: SourceStatus = SourceStatus.UNKNOWN,
    val lastCheckedAt: Long? = null,
    val lastError: String? = null,
    val mimeType: String? = null
)

data class DiscoveryFeed(
    val id: String = UUID.randomUUID().toString(),
    val channelId: String,
    val url: String,
    val enabled: Boolean = true
)

data class MirrorCandidate(
    val id: String = UUID.randomUUID().toString(),
    val channelId: String,
    val url: String,
    val kind: StreamKind,
    val foundFrom: String,
    val reason: String,
    val discoveredAt: Long = System.currentTimeMillis()
)

data class ProbeResult(
    val status: SourceStatus,
    val statusCode: Int?,
    val contentType: String?,
    val elapsedMs: Long,
    val message: String
)


data class CachedArticle(
    val id: String,
    val channelId: String,
    val title: String,
    val summary: String,
    val body: String,
    val sourceUrl: String,
    val publishedAt: Long,
    val cachedAt: Long = System.currentTimeMillis()
)
