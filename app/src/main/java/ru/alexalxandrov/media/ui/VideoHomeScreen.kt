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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tv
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
fun VideoHomeScreen(
    channels: List<MediaChannel>,
    sources: List<StreamSource>,
    onPlay: (MediaChannel, StreamSource) -> Unit
) {
    val videoSources = channels.flatMap { channel ->
        sources.filter {
            it.channelId == channel.id && it.enabled && it.kind == StreamKind.TV
        }.map { channel to it }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("ВИДЕОЭФИР", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Отдельный список телевизионных видеопотоков. Радиоисточники здесь не отображаются.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        if (videoSources.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Text(
                    "Видеопотоки пока не добавлены. Открой «Эфир», выбери канал и добавь источник типа TV.",
                    Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(videoSources, key = { (channel, source) -> source.id }) { (channel, source) ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Tv,
                                contentDescription = null,
                                modifier = Modifier.size(34.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column(
                                Modifier.weight(1f).padding(horizontal = 12.dp)
                            ) {
                                Text(channel.name, style = MaterialTheme.typography.titleMedium)
                                Text(source.label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    source.status.label + " · TV",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(onClick = { onPlay(channel, source) }) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Text("Смотреть")
                            }
                        }
                    }
                }
            }
        }
    }
}
