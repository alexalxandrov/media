package ru.alexalxandrov.media.logging

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel(val title: String) {
    INFO("ИНФО"),
    WARNING("ВНИМАНИЕ"),
    ERROR("ОШИБКА")
}

data class AppLogEntry(
    val id: Long,
    val time: Long,
    val level: LogLevel,
    val category: String,
    val message: String
)

object AppLog {
    private const val PREFS = "media_diagnostic_logs"
    private const val KEY_ENTRIES = "entries"
    private const val MAX_ENTRIES = 500
    private val lock = Any()
    private val mutableEntries = MutableStateFlow<List<AppLogEntry>>(emptyList())
    val entries: StateFlow<List<AppLogEntry>> = mutableEntries
    @Volatile private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        synchronized(lock) {
            if (preferences != null) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            preferences = prefs
            val restored = runCatching {
                val json = JSONArray(prefs.getString(KEY_ENTRIES, "[]") ?: "[]")
                buildList {
                    for (i in 0 until json.length()) {
                        val item = json.optJSONObject(i) ?: continue
                        add(
                            AppLogEntry(
                                id = item.optLong("id"),
                                time = item.optLong("time"),
                                level = runCatching {
                                    LogLevel.valueOf(item.optString("level"))
                                }.getOrDefault(LogLevel.INFO),
                                category = item.optString("category", "Приложение"),
                                message = item.optString("message")
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
            mutableEntries.value = restored.takeLast(MAX_ENTRIES)
            if (mutableEntries.value.isEmpty()) {
                info("Система", "Журнал запущен. Здесь будут сетевые события, поиск, воспроизведение и распознавание.")
            }
        }
    }

    fun info(category: String, message: String) = add(LogLevel.INFO, category, message)
    fun warning(category: String, message: String) = add(LogLevel.WARNING, category, message)
    fun error(category: String, message: String) = add(LogLevel.ERROR, category, message)

    private fun add(level: LogLevel, category: String, message: String) {
        val safeMessage = message.trim().take(1800)
        if (safeMessage.isBlank()) return
        synchronized(lock) {
            val item = AppLogEntry(
                id = System.nanoTime(),
                time = System.currentTimeMillis(),
                level = level,
                category = category.trim().ifBlank { "Приложение" }.take(50),
                message = safeMessage
            )
            val updated = (mutableEntries.value + item).takeLast(MAX_ENTRIES)
            mutableEntries.value = updated
            persist(updated)
        }
    }

    fun clear() {
        synchronized(lock) {
            mutableEntries.value = emptyList()
            preferences?.edit()?.remove(KEY_ENTRIES)?.apply()
        }
        info("Журнал", "Журнал очищен пользователем.")
    }

    fun copyText(): String {
        val formatter = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale("ru", "RU"))
        return mutableEntries.value.joinToString("\n") { entry ->
            "${formatter.format(Date(entry.time))} [${entry.level.title}] [${entry.category}] ${entry.message}"
        }
    }

    private fun persist(entries: List<AppLogEntry>) {
        val json = JSONArray()
        entries.forEach { entry ->
            json.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("time", entry.time)
                    .put("level", entry.level.name)
                    .put("category", entry.category)
                    .put("message", entry.message)
            )
        }
        preferences?.edit()?.putString(KEY_ENTRIES, json.toString())?.apply()
    }
}
