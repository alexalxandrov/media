package ru.alexalxandrov.media.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.alexalxandrov.media.data.StreamSource
import java.net.HttpURLConnection
import java.net.URL

@Composable
fun TextFeedScreen(source: StreamSource, onBack: () -> Unit) {
    var text by remember(source.id) { mutableStateOf("Подключение к текстовому потоку…") }
    var latestText by remember(source.id) { mutableStateOf("") }
    var initialized by remember(source.id) { mutableStateOf(false) }
    var autoScroll by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()

    LaunchedEffect(source.url) {
        while (true) {
            try {
                val body = withContext(Dispatchers.IO) {
                    val connection = URL(source.url).openConnection() as HttpURLConnection
                    connection.connectTimeout = 7000
                    connection.readTimeout = 7000
                    connection.setRequestProperty("User-Agent", "MediaReceiver/0.1")
                    try {
                        connection.inputStream.bufferedReader().use { it.readText() }
                    } finally {
                        connection.disconnect()
                    }
                }
                latestText = mergeTranscript(text.takeIf { initialized }.orEmpty(), cleanTranscript(body))
                if (!initialized) {
                    text = latestText
                    initialized = true
                }
                error = null
            } catch (exception: Exception) {
                error = exception.localizedMessage ?: "Не удалось загрузить текст"
            }
            delay(5000)
        }
    }

    LaunchedEffect(latestText) {
        if (!initialized || latestText.isBlank() || latestText == text) return@LaunchedEffect
        val suffix = latestText.removePrefix(text)
        if (suffix.isNotEmpty()) {
            suffix.chunked(6).forEach { chunk ->
                text = (text + chunk).takeLast(40_000)
                delay(18)
            }
        } else if (latestText.length > text.length) {
            text = latestText.takeLast(40_000)
        }
    }

    LaunchedEffect(text, autoScroll) {
        if (autoScroll) scroll.animateScrollTo(scroll.maxValue)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text(source.label, style = MaterialTheme.typography.titleMedium)
                Text("Живой текст · обновление каждые 5 секунд", style = MaterialTheme.typography.labelSmall)
            }
            IconButton(onClick = { autoScroll = !autoScroll }) {
                Icon(Icons.Default.VerticalAlignBottom, contentDescription = if (autoScroll) "Остановить автопрокрутку" else "Включить автопрокрутку")
            }
        }
        if (error != null) {
            Text(error!!, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        }
        Text(
            text,
            Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 18.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyLarge
        )
    }
}

private fun mergeTranscript(previous: String, incoming: String): String {
    if (previous.isBlank()) return incoming.takeLast(40_000)
    if (incoming.startsWith(previous)) return incoming.takeLast(40_000)
    if (previous.startsWith(incoming)) return previous.takeLast(40_000)

    val maxOverlap = minOf(previous.length, incoming.length, 2000)
    for (size in maxOverlap downTo 1) {
        if (previous.takeLast(size) == incoming.take(size)) {
            return (previous + incoming.drop(size)).takeLast(40_000)
        }
    }
    return (previous + "\n" + incoming).takeLast(40_000)
}

private fun cleanTranscript(raw: String): String {
    return raw.lineSequence()
        .filterNot { line ->
            val value = line.trim()
            value.isBlank() ||
                value.equals("WEBVTT", true) ||
                value.matches(Regex("\\d{2}:\\d{2}:\\d{2}[.,]\\d{3} -->.*")) ||
                value.matches(Regex("\\d{2}:\\d{2}[.,]\\d{3} -->.*")) ||
                value.matches(Regex("\\d+"))
        }
        .joinToString("\n")
        .trim()
        .ifBlank { "Текстовый поток пока не содержит новых фрагментов." }
}
