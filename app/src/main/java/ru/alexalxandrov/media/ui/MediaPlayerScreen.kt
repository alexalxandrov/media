package ru.alexalxandrov.media.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import ru.alexalxandrov.media.data.StreamSource

@Composable
fun MediaPlayerScreen(
    source: StreamSource,
    alternatives: List<StreamSource>,
    onBack: () -> Unit,
    onFailed: (String) -> Unit
) {
    val context = LocalContext.current
    val player = remember(source.id) { ExoPlayer.Builder(context).build() }
    var activeSource by remember(source.id) { mutableStateOf(source) }
    val triedIds = remember(source.id) { mutableStateOf(setOf(source.id)) }

    DisposableEffect(player, alternatives) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val next = alternatives.firstOrNull {
                    it.enabled && it.kind == source.kind && it.id !in triedIds.value
                }
                if (next != null) {
                    triedIds.value = triedIds.value + next.id
                    activeSource = next
                    player.setMediaItem(MediaItem.fromUri(next.url))
                    player.prepare()
                    player.playWhenReady = true
                } else {
                    onFailed(activeSource.id)
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(source.id, source.url) {
        activeSource = source
        player.setMediaItem(MediaItem.fromUri(source.url))
        player.prepare()
        player.playWhenReady = true
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Назад") }
            Column(Modifier.weight(1f)) {
                Text(activeSource.label, style = MaterialTheme.typography.titleMedium)
                Text(activeSource.kind.label + " · приоритет " + activeSource.priority, style = MaterialTheme.typography.labelSmall)
            }
        }
        AndroidView(
            factory = { PlayerView(it).apply { this.player = player; useController = true } },
            update = { it.player = player },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )
        Text(
            "При ошибке плеер последовательно пробует следующие активные источники того же типа.",
            Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
