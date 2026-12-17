package ru.alexalxandrov.media.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.alexalxandrov.media.data.CachedArticle
import ru.alexalxandrov.media.data.MediaChannel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentLibraryScreen(
    channels: List<MediaChannel>,
    articles: List<CachedArticle>,
    busy: Boolean,
    onSync: () -> Unit,
    onOpen: (CachedArticle) -> Unit
) {
    val channelNames = remember(channels) { channels.associate { it.id to it.name } }
    var query by remember { mutableStateOf("") }
    var selectedChannel by remember { mutableStateOf("all") }
    val visible = remember(articles, query, selectedChannel) {
        articles.filter { item ->
            (selectedChannel == "all" || item.channelId == selectedChannel) &&
                (query.isBlank() ||
                    item.title.contains(query, ignoreCase = true) ||
                    item.summary.contains(query, ignoreCase = true) ||
                    item.body.contains(query, ignoreCase = true))
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Текстовая библиотека", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Материалы загружаются в приложение и остаются доступны офлайн.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(onClick = onSync, enabled = !busy) {
                Icon(Icons.Default.CloudDownload, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(if (busy) "Загрузка…" else "Загрузить")
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            placeholder = { Text("Поиск по сохранённым материалам") }
        )
        Spacer(Modifier.height(8.dp))
        ScrollableTabRow(
            selectedTabIndex = (listOf("all") + channels.map { it.id }).indexOf(selectedChannel).coerceAtLeast(0),
            edgePadding = 0.dp
        ) {
            Tab(selected = selectedChannel == "all", onClick = { selectedChannel = "all" }, text = { Text("Все") })
            channels.forEach { channel ->
                Tab(
                    selected = selectedChannel == channel.id,
                    onClick = { selectedChannel = channel.id },
                    text = { Text(channel.name, maxLines = 1) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        if (visible.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (articles.isEmpty()) "Библиотека пока пуста" else "Ничего не найдено",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        if (articles.isEmpty())
                            "Нажми «Загрузить». Media проверит RSS, официальные страницы и резервный текстовый поиск. Найденные материалы будут сохранены локально."
                        else "Измени запрос или выбери другой канал.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(9.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                items(visible, key = { it.id }) { article ->
                    Card(
                        onClick = { onOpen(article) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    channelNames[article.channelId] ?: article.channelId,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    Icons.Default.OfflinePin,
                                    contentDescription = "Сохранено офлайн",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(formatDate(article.publishedAt), style = MaterialTheme.typography.labelSmall)
                            }
                            Text(article.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            if (article.summary.isNotBlank()) {
                                Text(
                                    article.summary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 3,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                "Сохранено в приложении · " + article.body.length + " символов",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ArticleReaderScreen(
    article: CachedArticle,
    channelName: String
) {
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Text(channelName.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(7.dp))
        Text(article.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            formatDate(article.publishedAt) + " · офлайн-копия внутри Media",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (article.summary.isNotBlank() && article.summary != article.body.take(article.summary.length)) {
            Spacer(Modifier.height(14.dp))
            Text(
                article.summary,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 15.dp))
        Text(
            article.body,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 29.sp)
        )
        Spacer(Modifier.height(18.dp))
        Text(
            "Материал загружен в локальную библиотеку. Исходный адрес: " + article.sourceUrl,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
    }
}

private fun formatDate(timestamp: Long): String =
    runCatching {
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale("ru")).format(Date(timestamp))
    }.getOrDefault("")
