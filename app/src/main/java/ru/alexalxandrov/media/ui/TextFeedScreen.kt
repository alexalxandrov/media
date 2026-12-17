package ru.alexalxandrov.media.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.alexalxandrov.media.data.StreamSource
import ru.alexalxandrov.media.network.LiveStreamInspector
import ru.alexalxandrov.media.network.LiveStreamState
import ru.alexalxandrov.media.speech.LiveTranscriber
import ru.alexalxandrov.media.speech.SpeechPlayerFactory
import ru.alexalxandrov.media.speech.TranscriptionStatus
import ru.alexalxandrov.media.logging.AppLog

@OptIn(UnstableApi::class)
@Composable
fun TextFeedScreen(source: StreamSource) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember(source.id) { SpeechPlayerFactory.create(context, audioOnly = true) }
    val transcription by LiveTranscriber.state.collectAsState()
    val scroll = rememberScrollState()
    var isPlaying by remember(source.id) { mutableStateOf(false) }
    var liveWarning by remember(source.id) { mutableStateOf<String?>(null) }
    var playbackError by remember(source.id) { mutableStateOf<String?>(null) }
    var downloadingModel by remember(source.id) { mutableStateOf(false) }
    var downloadingSpeakerModel by remember(source.id) { mutableStateOf(false) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                AppLog.info(
                    "Текстовый эфир",
                    if (playing) "Аудиопоток «" + source.label + "» воспроизводится."
                    else "Аудиопоток «" + source.label + "» приостановлен."
                )
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> AppLog.info("Текстовый эфир", "Буферизация аудиопотока «" + source.label + "».")
                    Player.STATE_READY -> AppLog.info("Текстовый эфир", "Аудиопоток «" + source.label + "» готов.")
                    Player.STATE_ENDED -> AppLog.warning("Текстовый эфир", "Аудиопоток «" + source.label + "» завершился.")
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                AppLog.error(
                    "Текстовый эфир",
                    "Ошибка аудиопотока «" + source.label + "»: " + error.errorCodeName +
                        " · " + (error.localizedMessage ?: "нет описания")
                )
                playbackError = "Ошибка аудиопотока: " + error.errorCodeName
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
        LiveTranscriber.stop()
        playbackError = null
        liveWarning = null
        AppLog.info("Текстовый эфир", "Проверяю аудиопоток «" + source.label + "»: " + source.url)
        val inspection = withContext(Dispatchers.IO) {
            LiveStreamInspector.inspect(source.url, context)
        }
        AppLog.info("Текстовый эфир", "Проверка «" + source.label + "»: " + inspection.state.name + " · " + inspection.detail)
        if (inspection.state == LiveStreamState.VIDEO_ON_DEMAND) {
            AppLog.warning("Текстовый эфир", "Адрес «" + source.label + "» определён как запись/VOD.")
            playbackError = inspection.detail + ". Текстовый эфир не запущен."
            return@LaunchedEffect
        }
        if (inspection.state == LiveStreamState.UNKNOWN) {
            liveWarning = "Прямой эфир не подтверждён: " + inspection.detail
        }

        player.setMediaItem(MediaItem.fromUri(source.url))
        player.prepare()
        player.playWhenReady = true
        LiveTranscriber.start(context, source.id + "-text-only")
    }

    LaunchedEffect(transcription.text, transcription.partial) {
        scroll.animateScrollTo(scroll.maxValue)
    }

    fun installModelAndStart() {
        scope.launch {
            downloadingModel = true
            try {
                LiveTranscriber.downloadRussianModel(context)
                if (LiveTranscriber.hasRussianModel(context)) {
                    LiveTranscriber.start(context, source.id + "-text-only")
                }
            } finally {
                downloadingModel = false
            }
        }
    }

    fun installSpeakerModel() {
        scope.launch {
            downloadingSpeakerModel = true
            try {
                LiveTranscriber.downloadSpeakerModel(context)
            } finally {
                downloadingSpeakerModel = false
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            Column(Modifier.padding(17.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(9.dp)
                            .background(
                                if (isPlaying) Color(0xFF42B883) else MaterialTheme.colorScheme.outline,
                                RoundedCornerShape(50)
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "ТЕКСТОВЫЙ ЭФИР",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (isPlaying) "LIVE" else "ПАУЗА",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(source.label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(5.dp))
                Text(
                    transcription.statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (transcription.speakerModelInstalling) {
                    Spacer(Modifier.height(8.dp))
                    Text("Устанавливаю определение говорящих…", style = MaterialTheme.typography.labelSmall)
                    LinearProgressIndicator(
                        progress = { transcription.speakerModelProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (!transcription.speakerModelInstalled) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Чтобы подписывать реплики разными голосами, нужна дополнительная модель Vosk (~13 МБ).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = ::installSpeakerModel,
                        enabled = !downloadingSpeakerModel
                    ) {
                        Text(if (downloadingSpeakerModel) "Загружаю модель голосов…" else "Включить определение говорящих")
                    }
                }
                if (transcription.speakerModelError != null) {
                    Text(
                        transcription.speakerModelError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                if (transcription.status == TranscriptionStatus.DOWNLOADING) {
                    Spacer(Modifier.height(9.dp))
                    LinearProgressIndicator(
                        progress = { transcription.progress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (liveWarning != null) {
                    Spacer(Modifier.height(7.dp))
                    Text(liveWarning!!, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("РАСШИФРОВКА", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { LiveTranscriber.clearTranscript() }) {
                Icon(Icons.Default.DeleteSweep, contentDescription = "Очистить расшифровку")
            }
        }

        Card(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Column(
                Modifier.fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(horizontal = 18.dp, vertical = 17.dp)
            ) {
                if (transcription.text.isBlank() && transcription.partial.isBlank()) {
                    Text(
                        "Речь из выбранного радио- или телеканала появится здесь автоматически.",
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp, lineHeight = 30.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        transcription.text.takeLast(32_000).split("\n\n").filter { it.isNotBlank() }.forEach { block ->
                            val firstLine = block.substringBefore("\n")
                            val hasSpeaker = firstLine.startsWith("Спикер ") && block.contains("\n")
                            if (hasSpeaker) {
                                Text(
                                    firstLine.removeSuffix(":"),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    block.substringAfter("\n"),
                                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp, lineHeight = 30.sp),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            } else {
                                Text(
                                    block,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp, lineHeight = 30.sp),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                    if (transcription.partial.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            LiveTranscriber.formatRussianSegment(transcription.partial),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 19.sp,
                                lineHeight = 30.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        if (transcription.status == TranscriptionStatus.NEEDS_MODEL ||
            (transcription.status == TranscriptionStatus.ERROR && !LiveTranscriber.hasRussianModel(context))
        ) {
            Spacer(Modifier.height(9.dp))
            Button(
                onClick = ::installModelAndStart,
                enabled = !downloadingModel,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (downloadingModel) "Загружаю модель…" else "Скачать русскую модель · 45 МБ")
            }
        } else if (transcription.status == TranscriptionStatus.ERROR) {
            Spacer(Modifier.height(8.dp))
            Text(
                transcription.error ?: "Ошибка распознавания",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(
                onClick = { LiveTranscriber.start(context, source.id + "-text-only") },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Повторить распознавание") }
        }

        if (playbackError != null) {
            Spacer(Modifier.height(8.dp))
            Text(playbackError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { if (player.isPlaying) player.pause() else player.play() },
            enabled = player.mediaItemCount > 0,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (isPlaying) "Пауза" else "Продолжить")
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "Распознавание выполняется на телефоне. Модель скачивается один раз; микрофон и облачная передача звука не используются.",
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
