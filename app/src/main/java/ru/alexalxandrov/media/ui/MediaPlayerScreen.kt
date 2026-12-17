package ru.alexalxandrov.media.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.PlayerControlView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.alexalxandrov.media.data.StreamKind
import ru.alexalxandrov.media.data.StreamSource
import ru.alexalxandrov.media.network.LiveStreamInspector
import ru.alexalxandrov.media.network.LiveStreamState
import ru.alexalxandrov.media.speech.LiveTranscriber
import ru.alexalxandrov.media.speech.SpeechPlayerFactory
import ru.alexalxandrov.media.speech.TranscriptionStatus
import ru.alexalxandrov.media.logging.AppLog

@OptIn(UnstableApi::class)
@Composable
fun MediaPlayerScreen(
    source: StreamSource,
    alternatives: List<StreamSource>,
    onFailed: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember(source.id) { SpeechPlayerFactory.create(context) }
    val transcription by LiveTranscriber.state.collectAsState()

    var activeSource by remember(source.id) { mutableStateOf(source) }
    val triedIds = remember(source.id) { mutableStateOf(setOf(source.id)) }
    var subtitlesEnabled by remember(source.id) { mutableStateOf(false) }
    var liveStatus by remember(source.id) { mutableStateOf("Проверяю прямой эфир…") }
    var playbackMessage by remember(source.id) { mutableStateOf<String?>(null) }
    var isPlaying by remember(source.id) { mutableStateOf(false) }
    var downloadingModel by remember(source.id) { mutableStateOf(false) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                AppLog.info(
                    "Воспроизведение",
                    if (playing) "Поток «" + activeSource.label + "»: воспроизведение началось."
                    else "Поток «" + activeSource.label + "»: воспроизведение приостановлено."
                )
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> AppLog.info("Воспроизведение", "Буферизация потока «" + activeSource.label + "».")
                    Player.STATE_READY -> AppLog.info("Воспроизведение", "Поток «" + activeSource.label + "» готов.")
                    Player.STATE_ENDED -> AppLog.warning("Воспроизведение", "Поток «" + activeSource.label + "» завершился.")
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                AppLog.error(
                    "Воспроизведение",
                    "Ошибка потока «" + activeSource.label + "»: " + error.errorCodeName +
                        " · " + (error.localizedMessage ?: "нет описания")
                )
                scope.launch {
                    val remaining = alternatives.filter {
                        it.enabled && it.kind == source.kind && it.id !in triedIds.value
                    }.sortedBy { it.priority }
                    var started = false
                    for (next in remaining) {
                        triedIds.value = triedIds.value + next.id
                        AppLog.info("Воспроизведение", "Пробую резервный источник «" + next.label + "».")
                        val inspection = withContext(Dispatchers.IO) {
                            LiveStreamInspector.inspect(next.url, context)
                        }
                        if (inspection.state == LiveStreamState.VIDEO_ON_DEMAND) {
                            AppLog.warning("Воспроизведение", "Резервный адрес «" + next.label + "» оказался записью/VOD.")
                            continue
                        }

                        activeSource = next
                        liveStatus = when (inspection.state) {
                            LiveStreamState.LIVE -> "ПРЯМОЙ ЭФИР"
                            LiveStreamState.UNKNOWN -> "Live не подтверждён"
                            LiveStreamState.VIDEO_ON_DEMAND -> "ЗАПИСЬ / VOD"
                        }
                        player.setMediaItem(MediaItem.fromUri(next.url))
                        player.prepare()
                        player.playWhenReady = true
                        playbackMessage = null
                        started = true
                        break
                    }
                    if (!started) {
                        AppLog.error("Воспроизведение", "Не удалось запустить основной поток или любой резервный источник.")
                        playbackMessage = "Не найден доступный прямой эфир среди активных источников."
                        onFailed(playbackMessage!!)
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            LiveTranscriber.stop()
            player.release()
        }
    }

    LaunchedEffect(source.id, source.url) {
        playbackMessage = null
        AppLog.info("Воспроизведение", "Проверяю и запускаю «" + source.label + "»: " + source.url)
        liveStatus = "Проверяю прямой эфир…"
        val inspection = withContext(Dispatchers.IO) {
            LiveStreamInspector.inspect(source.url, context)
        }
        AppLog.info("Воспроизведение", "Проверка «" + source.label + "»: " + inspection.state.name + " · " + inspection.detail)
        if (inspection.state == LiveStreamState.VIDEO_ON_DEMAND) {
            liveStatus = "ЗАПИСЬ / VOD"
            playbackMessage = inspection.detail + ". Адрес не запущен как прямой эфир."
            return@LaunchedEffect
        }

        liveStatus = when (inspection.state) {
            LiveStreamState.LIVE -> "ПРЯМОЙ ЭФИР"
            LiveStreamState.UNKNOWN -> "Live не подтверждён"
            LiveStreamState.VIDEO_ON_DEMAND -> "ЗАПИСЬ / VOD"
        }
        if (inspection.state == LiveStreamState.UNKNOWN) {
            playbackMessage = "Тип эфира не подтверждён: " + inspection.detail
        }
        activeSource = source
        player.setMediaItem(MediaItem.fromUri(source.url))
        player.prepare()
        player.playWhenReady = true
    }

    LaunchedEffect(subtitlesEnabled, source.id) {
        if (subtitlesEnabled) {
            LiveTranscriber.start(context, source.id + "-video-subtitles")
        } else {
            LiveTranscriber.stop()
        }
    }

    fun downloadModelAndStart() {
        scope.launch {
            downloadingModel = true
            try {
                LiveTranscriber.downloadRussianModel(context)
                if (LiveTranscriber.hasRussianModel(context) && subtitlesEnabled) {
                    LiveTranscriber.start(context, source.id + "-video-subtitles")
                }
            } finally {
                downloadingModel = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(activeSource.label, style = MaterialTheme.typography.titleMedium)
                Text(
                    activeSource.kind.label + " · " + liveStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (liveStatus == "ПРЯМОЙ ЭФИР") Color(0xFF42B883)
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (source.kind == StreamKind.TV) {
                Column(horizontalAlignment = Alignment.End) {
                    Text("Субтитры", style = MaterialTheme.typography.labelSmall)
                    Switch(checked = subtitlesEnabled, onCheckedChange = { subtitlesEnabled = it })
                }
            }
        }

        if (source.kind == StreamKind.RADIO) {
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.Radio, contentDescription = null, modifier = Modifier.size(64.dp))
                        Spacer(Modifier.height(18.dp))
                        Text("РАДИОЭФИР", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(activeSource.label, style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(12.dp))
                        Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(48.dp))
                        Text("Аудиопоток", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(18.dp))
                AndroidView(
                    factory = { PlayerControlView(it).apply { this.player = player } },
                    update = { it.player = player },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.BottomCenter
            ) {
                AndroidView(
                    factory = {
                        PlayerView(it).apply {
                            this.player = player
                            useController = true
                            controllerAutoShow = true
                        }
                    },
                    update = { it.player = player },
                    modifier = Modifier.fillMaxSize()
                )

                if (subtitlesEnabled) {
                    val caption = transcription.partial.ifBlank {
                        transcription.text.takeLast(280)
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 48.dp),
                        color = Color.Black.copy(alpha = 0.80f),
                        contentColor = Color.White,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (caption.isNotBlank()) {
                                Text(
                                    caption,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 20.sp,
                                        lineHeight = 27.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    textAlign = TextAlign.Center
                                )
                            } else {
                                Text(
                                    transcription.statusLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    textAlign = TextAlign.Center
                                )
                                if (transcription.status == TranscriptionStatus.NEEDS_MODEL ||
                                    (transcription.status == TranscriptionStatus.ERROR &&
                                        !LiveTranscriber.hasRussianModel(context))
                                ) {
                                    Spacer(Modifier.height(8.dp))
                                    Button(
                                        onClick = ::downloadModelAndStart,
                                        enabled = !downloadingModel
                                    ) {
                                        Text(if (downloadingModel) "Загружаю…" else "Скачать русскую модель · 45 МБ")
                                    }
                                }
                                if (transcription.status == TranscriptionStatus.DOWNLOADING) {
                                    Spacer(Modifier.height(6.dp))
                                    LinearProgressIndicator(
                                        progress = { transcription.progress / 100f },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (playbackMessage != null) {
            Text(
                playbackMessage!!,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.tertiary,
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (source.kind == StreamKind.TV && subtitlesEnabled) {
            Text(
                "Локальное распознавание · " + transcription.statusLabel,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
