package ru.alexalxandrov.media.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import ru.alexalxandrov.media.data.*
import ru.alexalxandrov.media.network.NetworkRoute
import ru.alexalxandrov.media.logging.AppLog

private enum class AppTab(val title: String) {
    LIVE("Эфир"), VIDEO("Видео"), TEXT("Тексты"), CATALOG("Каталог"), CANDIDATES("Кандидаты"), LOGS("Логи"), SETTINGS("Настройки")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaApp(vm: MediaViewModel = viewModel()) {
    val channels by vm.channels.collectAsState()
    val sources by vm.sources.collectAsState()
    val feeds by vm.feeds.collectAsState()
    val candidates by vm.candidates.collectAsState()
    val message by vm.message.collectAsState()
    val busy by vm.busy.collectAsState()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val exportSourcesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            vm.exportSourcesJson { json ->
                val saved = runCatching {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                        it.write(json)
                    } ?: throw IllegalStateException("Не удалось открыть файл для записи")
                }
                scope.launch {
                    snackbar.showSnackbar(
                        if (saved.isSuccess) "Каталог источников экспортирован"
                        else "Ошибка экспорта: ${saved.exceptionOrNull()?.localizedMessage}"
                    )
                }
            }
        }
    }

    val importSourcesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val content = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalStateException("Не удалось прочитать файл")
            }
            if (content.isSuccess) {
                vm.importSourcesJson(content.getOrThrow())
            } else {
                scope.launch {
                    snackbar.showSnackbar("Ошибка чтения: ${content.exceptionOrNull()?.localizedMessage}")
                }
            }
        }
    }

    var tab by remember { mutableStateOf(AppTab.LIVE) }
    var selectedChannel by remember { mutableStateOf<MediaChannel?>(null) }
    var playerSource by remember { mutableStateOf<StreamSource?>(null) }
    var textSource by remember { mutableStateOf<StreamSource?>(null) }
    var playerFromVideoTab by remember { mutableStateOf(false) }
    var showAddFeed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { AppLog.initialize(context) }

    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message!!)
            vm.dismissMessage()
        }
    }

    val playbackSources = selectedChannel?.let { channel ->
        sources.filter {
            it.channelId == channel.id && it.enabled &&
                playerSource?.let { active -> it.kind == active.kind } != false &&
                it.kind != StreamKind.TEXT
        }.sortedBy { it.priority }
    }.orEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            when {
                                playerSource != null -> playerSource!!.label
                                textSource != null -> "Текстовый эфир"
                                selectedChannel != null -> selectedChannel!!.name
                                else -> "MEDIA"
                            }
                        )
                        if (playerSource == null && textSource == null) {
                            Text(
                                NetworkRoute.description(context),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (selectedChannel != null || playerSource != null || textSource != null) {
                        IconButton(onClick = {
                            when {
                                playerSource != null -> {
                                    playerSource = null
                                    if (playerFromVideoTab) selectedChannel = null
                                    playerFromVideoTab = false
                                }
                                textSource != null -> textSource = null
                                else -> selectedChannel = null
                            }
                        }) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "Назад")
                        }
                    }
                },
                actions = {
                    if (playerSource == null && textSource == null && selectedChannel == null) {
                        IconButton(onClick = { vm.refresh() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Обновить")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (selectedChannel == null && playerSource == null && textSource == null) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        Modifier.fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppTab.entries.forEach { item ->
                            val icon = when (item) {
                                AppTab.LIVE -> Icons.Default.PlayCircle
                                AppTab.VIDEO -> Icons.Default.Tv
                                AppTab.TEXT -> Icons.Default.Article
                                AppTab.CATALOG -> Icons.Default.LibraryBooks
                                AppTab.CANDIDATES -> Icons.Default.Search
                                AppTab.LOGS -> Icons.Default.List
                                AppTab.SETTINGS -> Icons.Default.Settings
                            }
                            TextButton(
                                onClick = { tab = item },
                                modifier = Modifier.widthIn(min = 66.dp),
                                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp),
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = if (tab == item) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(icon, contentDescription = item.title, modifier = Modifier.size(21.dp))
                                    Text(item.title, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                playerSource != null -> {
                    MediaPlayerScreen(
                        source = playerSource!!,
                        alternatives = playbackSources,
                        onFailed = { reason ->
                            scope.launch { snackbar.showSnackbar(reason) }
                        }
                    )
                }
                textSource != null -> TextFeedScreen(
                    source = textSource!!
                )
                selectedChannel != null -> ChannelDetailScreen(
                    channel = selectedChannel!!,
                    sources = sources.filter { it.channelId == selectedChannel!!.id }.sortedBy { it.priority },
                    busy = busy,
                    onAdd = { label, url, kind -> vm.addSource(selectedChannel!!, label, url, kind) },
                    onEdit = { source, label, url, kind -> vm.saveEditedSource(source, label, url, kind) },
                    onDelete = vm::deleteSource,
                    onMove = vm::moveSource,
                    onToggle = vm::toggleSource,
                    onProbe = vm::probe,
                    onProbeAll = { vm.probeAll(selectedChannel!!.id) },
                    onScan = { vm.scanMirrors(selectedChannel!!.id) },
                    onPlay = { source ->
                        playerFromVideoTab = false
                        playerSource = source
                        AppLog.info("Воспроизведение", "Запуск «" + source.label + "» (" + source.kind.label + ").")
                    },
                    onText = { source ->
                        playerFromVideoTab = false
                        textSource = source
                        AppLog.info("Расшифровка", "Выбран текстовый эфир «" + source.label + "».")
                    }
                )
                else -> when (tab) {
                    AppTab.LIVE -> ChannelListScreen(
                        title = "Прямой эфир",
                        subtitle = "Выбери вещателя. Источники можно добавлять и менять в карточке канала.",
                        channels = channels,
                        sources = sources,
                        onSelect = { selectedChannel = it }
                    )
                    AppTab.VIDEO -> VideoHomeScreen(
                        channels = channels,
                        sources = sources,
                        onPlay = { channel, source ->
                            selectedChannel = channel
                            playerSource = source
                            playerFromVideoTab = true
                            AppLog.info("Видео", "Открыт видеопоток «" + source.label + "» канала «" + channel.name + "».")
                        }
                    )
                    AppTab.LOGS -> LogsScreen()
                    AppTab.CATALOG -> ChannelListScreen(
                        title = "Каталог вещателей",
                        subtitle = "Каналы и их доступные потоки",
                        channels = channels,
                        sources = sources,
                        onSelect = { selectedChannel = it }
                    )
                    AppTab.TEXT -> LiveTextHomeScreen(
                        channels = channels,
                        sources = sources,
                        onSelect = {
                            textSource = it
                            AppLog.info("Расшифровка", "Выбран текстовый эфир «" + it.label + "».")
                        }
                    )
                    AppTab.CANDIDATES -> CandidatesScreen(
                        candidates = candidates,
                        channels = channels,
                        onAccept = vm::acceptCandidate,
                        onReject = vm::rejectCandidate,
                        onProbe = { candidate ->
                            scope.launch {
                                val result = ru.alexalxandrov.media.network.SourceProbe.check(candidate.url, context)
                                snackbar.showSnackbar("${result.status.label}: ${result.message}")
                            }
                        }
                    )
                    AppTab.SETTINGS -> SettingsScreen(
                        channels = channels,
                        feeds = feeds,
                        busy = busy,
                        onAddFeed = { showAddFeed = true },
                        onDeleteFeed = vm::deleteFeed,
                        onToggleFeed = vm::toggleFeed,
                        onExportSources = { exportSourcesLauncher.launch("media-sources.json") },
                        onImportSources = { importSourcesLauncher.launch(arrayOf("application/json", "text/json")) },
                        onScan = { vm.scanMirrors() },
                        onProbeAll = { vm.probeAll() },
                        onCatalogUpdate = vm::updateCatalog
                    )
                }
            }
        }
    }

    if (showAddFeed) {
        FeedEditorDialog(
            channels = channels,
            onDismiss = { showAddFeed = false },
            onSave = { channelId, url ->
                vm.addFeed(channelId, url)
                showAddFeed = false
            }
        )
    }
}

@Composable
private fun ChannelListScreen(
    title: String,
    subtitle: String,
    channels: List<MediaChannel>,
    sources: List<StreamSource>,
    onSelect: (MediaChannel) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(channels, key = { it.id }) { channel ->
                val channelSources = sources.filter { it.channelId == channel.id }
                val online = channelSources.count { it.enabled && it.status == SourceStatus.ONLINE }
                Card(onClick = { onSelect(channel) }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Podcasts, contentDescription = null, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(channel.name, style = MaterialTheme.typography.titleMedium)
                            Text(channel.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("${channelSources.size} источников · ${online} доступны", style = MaterialTheme.typography.labelSmall)
                        }
                        Icon(Icons.Default.ChevronRight, contentDescription = "Открыть")
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelDetailScreen(
    channel: MediaChannel,
    sources: List<StreamSource>,
    busy: Boolean,
    onAdd: (String, String, StreamKind) -> Unit,
    onEdit: (StreamSource, String, String, StreamKind) -> Unit,
    onDelete: (StreamSource) -> Unit,
    onMove: (StreamSource, Int) -> Unit,
    onToggle: (StreamSource, Boolean) -> Unit,
    onProbe: (StreamSource) -> Unit,
    onProbeAll: () -> Unit,
    onScan: () -> Unit,
    onPlay: (StreamSource) -> Unit,
    onText: (StreamSource) -> Unit
) {
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<StreamSource?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(8.dp))
        Text(channel.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Официальная страница: " + channel.website, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onProbeAll, enabled = !busy) {
                Icon(Icons.Default.WifiTethering, contentDescription = null)
                Spacer(Modifier.width(6.dp)); Text("Проверить всё")
            }
            OutlinedButton(onClick = onScan, enabled = !busy) {
                Icon(Icons.Default.ManageSearch, contentDescription = null)
                Spacer(Modifier.width(6.dp)); Text("Искать зеркала")
            }
            Button(onClick = { showAdd = true }) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("Источник")
            }
        }
        Spacer(Modifier.height(10.dp))
        if (sources.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Пока нет потоков", style = MaterialTheme.typography.titleMedium)
                    Text("Добавь прямой URL видеопотока, аудиопотока или файла субтитров WebVTT/SRT.")
                }
            }
        } else {
            Text("ПРИОРИТЕТ ИСТОЧНИКОВ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text("Стрелки меняют порядок автоматического подключения. Выключенные адреса пропускаются.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 10.dp)) {
                items(sources, key = { it.id }) { source ->
                    SourceCard(
                        modifier = Modifier.pointerInput(source.id) {
                            var dragDistance = 0f
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragDistance = 0f },
                                onDragEnd = { dragDistance = 0f }
                            ) { change, dragAmount ->
                                change.consume()
                                dragDistance += dragAmount.y
                                if (dragDistance > 72f) {
                                    onMove(source, 1)
                                    dragDistance = 0f
                                } else if (dragDistance < -72f) {
                                    onMove(source, -1)
                                    dragDistance = 0f
                                }
                            }
                        },
                        source = source,
                        onToggle = { onToggle(source, it) },
                        onProbe = { onProbe(source) },
                        onEdit = { editing = source },
                        onDelete = { onDelete(source) },
                        onUp = { onMove(source, -1) },
                        onDown = { onMove(source, 1) },
                        onPlay = { onPlay(source) },
                        onText = { onText(source) }
                    )
                }
            }
        }
    }

    if (showAdd) {
        SourceEditorDialog(
            title = "Добавить источник",
            initialLabel = "",
            initialUrl = "",
            initialKind = StreamKind.TV,
            onDismiss = { showAdd = false },
            onSave = { label, url, kind -> onAdd(label, url, kind); showAdd = false }
        )
    }
    editing?.let { source ->
        SourceEditorDialog(
            title = "Изменить источник",
            initialLabel = source.label,
            initialUrl = source.url,
            initialKind = source.kind,
            onDismiss = { editing = null },
            onSave = { label, url, kind -> onEdit(source, label, url, kind); editing = null }
        )
    }
}

@Composable
private fun SourceCard(
    source: StreamSource,
    modifier: Modifier = Modifier,
    onToggle: (Boolean) -> Unit,
    onProbe: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onPlay: () -> Unit,
    onText: () -> Unit
) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${source.priority}. ${source.label}", style = MaterialTheme.typography.titleSmall)
                    Text(source.kind.label + " · " + source.origin.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StatusBadge(source.status)
                Switch(checked = source.enabled, onCheckedChange = onToggle)
            }
            Text(source.url, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (source.lastError != null) {
                Text(source.lastError, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = onUp) { Icon(Icons.Default.ArrowUpward, contentDescription = "Приоритет выше") }
                IconButton(onClick = onDown) { Icon(Icons.Default.ArrowDownward, contentDescription = "Приоритет ниже") }
                TextButton(onClick = onProbe) { Icon(Icons.Default.NetworkCheck, contentDescription = null); Text("Проверить") }
                TextButton(onClick = onEdit) { Icon(Icons.Default.Edit, contentDescription = null); Text("Изменить") }
                IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "Удалить") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (source.kind == StreamKind.TV || source.kind == StreamKind.RADIO) {
                    Button(onClick = onPlay, enabled = source.enabled) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null); Text(if (source.kind == StreamKind.TV) "Смотреть" else "Слушать")
                    }
                    OutlinedButton(onClick = onText, enabled = source.enabled) {
                        Icon(Icons.Default.Subject, contentDescription = null); Text("Только текст")
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(status: SourceStatus) {
    val color = when (status) {
        SourceStatus.ONLINE -> MaterialTheme.colorScheme.primary
        SourceStatus.OFFLINE -> MaterialTheme.colorScheme.error
        SourceStatus.PROTECTED -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(status.label, color = color, style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun CandidatesScreen(
    candidates: List<MirrorCandidate>,
    channels: List<MediaChannel>,
    onAccept: (MirrorCandidate) -> Unit,
    onReject: (MirrorCandidate) -> Unit,
    onProbe: (MirrorCandidate) -> Unit
) {
    val names = channels.associate { it.id to it.name }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Найденные зеркала", style = MaterialTheme.typography.headlineSmall)
        Text("Кандидаты не активируются автоматически. Проверь адрес и подтверди добавление.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        if (candidates.isEmpty()) {
            Text("Пока нет прямых ссылок на поток. Запусти поиск в Настройках: приложение проверяет публичную выдачу и добавленные ленты.")
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(candidates, key = { it.id }) { candidate ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(names[candidate.channelId] ?: candidate.channelId, style = MaterialTheme.typography.titleSmall)
                        Text(candidate.url, style = MaterialTheme.typography.bodySmall)
                        Text(candidate.kind.label + " · " + candidate.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Найдено в: " + candidate.foundFrom, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onProbe(candidate) }) { Text("Проверить") }
                            Button(onClick = { onAccept(candidate) }) { Icon(Icons.Default.Check, contentDescription = null); Text("Добавить") }
                            TextButton(onClick = { onReject(candidate) }) { Text("Отклонить") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    channels: List<MediaChannel>,
    feeds: List<DiscoveryFeed>,
    busy: Boolean,
    onAddFeed: () -> Unit,
    onDeleteFeed: (DiscoveryFeed) -> Unit,
    onToggleFeed: (DiscoveryFeed, Boolean) -> Unit,
    onExportSources: () -> Unit,
    onImportSources: () -> Unit,
    onScan: () -> Unit,
    onProbeAll: () -> Unit,
    onCatalogUpdate: () -> Unit
) {
    val names = channels.associate { it.id to it.name }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Сеть и обнаружение", style = MaterialTheme.typography.headlineSmall)
        Text("Каждый сетевой запрос сначала пробует доступные физические сети напрямую, затем системный маршрут (включая VPN/Orbot). VPN не отключается.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onScan, enabled = !busy) { Icon(Icons.Default.Search, contentDescription = null); Text("Искать сейчас") }
            OutlinedButton(onClick = onProbeAll, enabled = !busy) { Icon(Icons.Default.WifiTethering, contentDescription = null); Text("Проверить всё") }
        }
        OutlinedButton(onClick = onCatalogUpdate, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.CloudDownload, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Обновить общий каталог зеркал")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onExportSources, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.FileUpload, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Экспорт JSON")
            }
            OutlinedButton(onClick = onImportSources, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.FileDownload, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Импорт JSON")
            }
        }
        Text(
            "Импортированные источники добавляются выключенными. Сначала проверь адрес, затем включи его.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Ленты обнаружения", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = onAddFeed) { Icon(Icons.Default.Add, contentDescription = "Добавить ленту") }
        }
        Text("Поиск выполняется отдельно для Дождя и Радио Свобода через Bing, DuckDuckGo, Google News RSS, Яндекс и Jina Search. Прямое подключение пробуется раньше VPN/Tor-маршрута. Найденные URL остаются кандидатами до проверки.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(feeds, key = { it.id }) { feed ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(names[feed.channelId] ?: feed.channelId, style = MaterialTheme.typography.titleSmall)
                            Text(feed.url, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (feed.enabled) "Включена · проверяется каждые 12 часов" else "Отключена", style = MaterialTheme.typography.labelSmall)
                        }
                        Switch(checked = feed.enabled, onCheckedChange = { onToggleFeed(feed, it) })
                        IconButton(onClick = { onDeleteFeed(feed) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Удалить ленту")
                        }
                    }
                }
            }
        }
        if (feeds.isEmpty()) {
            Text("Дополнительные ленты не добавлены. Встроенный поиск работает и без них.", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SourceEditorDialog(
    title: String,
    initialLabel: String,
    initialUrl: String,
    initialKind: StreamKind,
    onDismiss: () -> Unit,
    onSave: (String, String, StreamKind) -> Unit
) {
    var label by remember { mutableStateOf(initialLabel) }
    var url by remember { mutableStateOf(initialUrl) }
    var kind by remember { mutableStateOf(initialKind) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(label, { label = it }, label = { Text("Название") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("URL потока") }, placeholder = { Text("https://…") })
                Text("Тип источника", style = MaterialTheme.typography.labelMedium)
                StreamKind.entries.filter { it != StreamKind.TEXT }.forEach { option ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = kind == option, onClick = { kind = option })
                        Text(option.label)
                    }
                }
                Text("Принимаются HTTP(S) потоки TV или RADIO. Текст распознаётся из их звука автоматически.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = { onSave(label, url, kind) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

@Composable
private fun FeedEditorDialog(
    channels: List<MediaChannel>,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var selected by remember(channels) { mutableStateOf(channels.firstOrNull()?.id.orEmpty()) }
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Добавить ленту поиска") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Для какого вещателя искать адреса?")
                channels.forEach { channel ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected == channel.id, onClick = { selected = channel.id })
                        Text(channel.name)
                    }
                }
                OutlinedTextField(url, { url = it }, label = { Text("URL RSS / Atom / HTML") }, placeholder = { Text("https://example.org/search") })
            }
        },
        confirmButton = { Button(onClick = { onSave(selected, url) }, enabled = selected.isNotBlank() && url.isNotBlank()) { Text("Добавить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}
