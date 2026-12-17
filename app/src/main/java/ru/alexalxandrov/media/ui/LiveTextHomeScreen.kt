package ru.alexalxandrov.media.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.alexalxandrov.media.data.MediaChannel
import ru.alexalxandrov.media.data.StreamKind
import ru.alexalxandrov.media.data.StreamSource

@Composable
fun LiveTextHomeScreen(
    channels: List<MediaChannel>,
    sources: List<StreamSource>,
    onSelect: (StreamSource) -> Unit
) {
    val available = sources.filter { it.enabled && it.kind != StreamKind.TEXT }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text("ЖИВАЯ РАСШИФРОВКА", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Текст создаётся прямо из звука эфира на телефоне. Никакие статьи заранее не загружаются.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        if (available.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Нет включённых аудио/видеопотоков", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Открой «Эфир» или «Каталог», выбери Дождь или Радио Свобода и проверь источник. После включения он появится здесь.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(available, key = { it.id }) { source ->
                    val channelName = channels.firstOrNull { it.id == source.channelId }?.name
                        ?: source.channelId
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (source.kind == StreamKind.RADIO) Icons.Default.Radio
                                else Icons.Default.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(34.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(channelName, style = MaterialTheme.typography.titleMedium)
                                Text(source.label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (source.kind == StreamKind.TV) "Аудиодорожка телевизионного эфира"
                                    else "Радио · аудиопоток",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(onClick = { onSelect(source) }) {
                                Icon(Icons.Default.Subtitles, contentDescription = null)
                                Text("Текст")
                            }
                        }
                    }
                }
            }
        }
    }
}
