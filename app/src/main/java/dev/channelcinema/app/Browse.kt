package dev.channelcinema.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.channelcinema.core.database.DurationBucket
import dev.channelcinema.core.database.SourceRef
import dev.channelcinema.core.database.VideoFilter
import dev.channelcinema.core.database.VideoQueries
import dev.channelcinema.core.database.VideoSort
import dev.channelcinema.core.database.WatchedFilter
import dev.channelcinema.core.database.toEntity
import dev.channelcinema.core.database.toModel
import dev.channelcinema.core.model.Confidence
import dev.channelcinema.core.model.Source
import dev.channelcinema.core.model.SourceType
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.model.VideoKind
import dev.channelcinema.core.model.WatchState
import dev.channelcinema.core.telegram.ChatInfo
import dev.channelcinema.core.telegram.LinkResult
import dev.channelcinema.core.telegram.read
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

fun fmtSize(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    else -> "${b shr 10} KB"
}

fun fmtDur(sec: Long): String = (sec / 3600).let { h -> if (h > 0) "%d:%02d:%02d".format(h, sec / 60 % 60, sec % 60) else "%d:%02d".format(sec / 60, sec % 60) }

/** Minithumbnail placeholder first, then the thumbnail downloaded at low priority. */
@Composable
fun TdImage(graph: AppGraph, mini: ByteArray?, fileId: Int, modifier: Modifier = Modifier) {
    val full by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, fileId) {
        if (fileId == 0) return@produceState
        value = runCatching {
            val f = graph.td.send(TdApi.DownloadFile(fileId, 1, 0, 0, true))
            f.local.path.takeIf { it.isNotEmpty() }?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() }
        }.getOrNull()
    }
    val placeholder = remember(mini) { mini?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    val img = full ?: placeholder
    if (img != null) Image(img, null, modifier, contentScale = ContentScale.Crop) else Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant))
}

@Composable
fun ConnectionBanner(graph: AppGraph) {
    val c by graph.connection.collectAsState()
    val limited by graph.speedLimited.collectAsState()
    if (c != "Ready") Text(c, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).padding(6.dp))
    if (limited) Text("Telegram is limiting download speed for this account (Premium removes the limit).", Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(6.dp), style = MaterialTheme.typography.bodySmall)
}

@Composable
fun SessionBar(graph: AppGraph) {
    val sessions by graph.playback.sessions.active.collectAsState()
    val s = sessions.firstOrNull { it.primary } ?: return
    var ahead by remember { mutableStateOf(0L) }
    LaunchedEffect(s.id) { while (true) { ahead = graph.playback.sessions.primaries().firstOrNull()?.snapshot()?.prefixAtPlayhead ?: 0; delay(1000) } }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Streaming to ${s.playerLabel} \u00B7 ${s.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Buffered ${ahead shr 20} MB ahead", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { graph.playback.stopAll() }) { Text("Stop") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoCard(graph: AppGraph, v: VideoItem, w: WatchState?, selected: Boolean = false, onClick: () -> Unit, onLong: () -> Unit = {}) {
    Card(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLong)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            TdImage(graph, v.minithumb, v.thumbFileIdCache, Modifier.fillMaxSize())
            Text(
                if (v.kind == VideoKind.DOCUMENT) v.ext.uppercase() else v.durationSec?.let { fmtDur(it.toLong()) } ?: "",
                Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color(0xAA000000)).padding(horizontal = 4.dp), color = Color.White, style = MaterialTheme.typography.labelSmall,
            )
            if (v.isProtected) Icon(Icons.Filled.Lock, "Protected", Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp), tint = Color.White)
            if (w?.completed == true) Icon(Icons.Filled.CheckCircle, "Watched", Modifier.align(Alignment.TopStart).padding(4.dp).size(18.dp), tint = Color.White)
            if (v.confidence == Confidence.LOW) Text("?", Modifier.align(Alignment.TopStart).padding(4.dp).background(Color(0xAA000000)).padding(horizontal = 4.dp), color = Color.White)
            if (selected) Box(Modifier.fillMaxSize().background(Color(0x663366FF)))
            if (w != null && !w.completed && w.progress > 0f) LinearProgressIndicator(progress = { w.progress }, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
        }
        Column(Modifier.padding(8.dp)) {
            Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text("${fmtSize(v.sizeBytes)} \u00B7 ${java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(v.date * 1000))}", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
fun VideoRow(graph: AppGraph, items: List<VideoItem>, watch: Map<Long, WatchState> = emptyMap(), onOpen: (VideoItem) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) {
        items(items, key = { "${it.chatId}:${it.messageId}" }) { v -> Box(Modifier.width(200.dp)) { VideoCard(graph, v, watch[v.messageId], onClick = { onOpen(v) }) } }
    }
}

@Composable
fun HomeScreen(graph: AppGraph, onOpen: (VideoItem) -> Unit, onSource: (Source) -> Unit) {
    val a by graph.accountId.collectAsState()
    val cont by graph.db.watch().observeContinueWatching(a, System.currentTimeMillis() - 90L * 86400_000, 20).map { l -> l.map { it.toModel() } }.collectAsState(emptyList())
    val recent by graph.db.videos().observeRecent(a, System.currentTimeMillis() / 1000 - 7 * 86400, 20).map { l -> l.map { it.toModel() } }.collectAsState(emptyList())
    val sources by graph.db.sources().observe(a).map { l -> l.map { it.toModel() } }.collectAsState(emptyList())
    val watchLater by remember(a) { kotlinx.coroutines.flow.flow { emit(graph.db.lists().watchLater(a)) }.let { it } }.collectAsState(null)
    val wl by remember(watchLater) { watchLater?.let { graph.db.lists().observeVideos(it.id).map { l -> l.map { v -> v.toModel() } } } ?: kotlinx.coroutines.flow.flowOf(emptyList()) }.collectAsState(emptyList())
    val states by graph.db.watch().observeAll(a).map { l -> l.associate { it.messageId to it.toModel() } }.collectAsState(emptyMap())
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            sources.isEmpty() -> item { Text("Add a source in Library to build your catalog.", Modifier.padding(24.dp)) }
            cont.isEmpty() && recent.isEmpty() && wl.isEmpty() -> item { Text("Sources are indexing. Open a source in Library to browse its catalog.", Modifier.padding(24.dp)) }
        }
        if (cont.isNotEmpty()) item { Section("Continue Watching") { VideoRow(graph, cont, states, onOpen) } }
        if (sources.any { it.isFavorite }) item {
            Section("Favorite sources") { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) { items(sources.filter { it.isFavorite }) { s -> androidx.compose.material3.AssistChip(onClick = { onSource(s) }, label = { Text(s.title) }) } } }
        }
        if (recent.isNotEmpty()) item { Section("Recently added") { VideoRow(graph, recent, states, onOpen) } }
        if (wl.isNotEmpty()) item { Section("Watch Later") { VideoRow(graph, wl, states, onOpen) } }
    }
}

@Composable
fun Section(title: String, content: @Composable () -> Unit) {
    Column { Text(title, Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium); content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(graph: AppGraph, onSource: (Source) -> Unit, onPost: (Long, Long) -> Unit) {
    val a by graph.accountId.collectAsState()
    val sources by graph.db.sources().observe(a).map { l -> l.map { it.toModel() } }.collectAsState(emptyList())
    val index by graph.db.sourceIndex().observeAll(a).collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    Scaffold(floatingActionButton = { FloatingActionButton(onClick = { adding = true }) { Icon(Icons.Filled.Add, "Add source") } }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item { Text("Library", Modifier.padding(16.dp), style = MaterialTheme.typography.headlineSmall) }
            if (sources.isEmpty()) item { Text("No sources yet. Tap + to add channels, groups or chats.", Modifier.padding(16.dp)) }
            items(sources.filter { !it.hidden }, key = { "${it.chatId}:${it.topicId}" }) { s ->
                val ix = index.firstOrNull { it.chatId == s.chatId && it.topicId == s.topicId }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { onSource(s) }.padding(12.dp)) {
                        Text(s.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            buildString {
                                append(s.type.name.lowercase())
                                if (ix != null) append(" \u00B7 ~${ix.approxVideoCount} videos")
                                if (ix != null && !(ix.videoComplete && ix.docComplete)) append(" \u00B7 indexing")
                                if (s.accessState == dev.channelcinema.core.model.AccessState.LOST) append(" \u00B7 access lost")
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    IconButton(onClick = { scope.launch { graph.db.sources().setFavorite(a, s.chatId, s.topicId, !s.isFavorite) } }) {
                        Icon(if (s.isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder, "Favorite")
                    }
                    TextButton(onClick = { scope.launch { graph.db.sources().setHidden(a, s.chatId, s.topicId, true) } }) { Text("Hide") }
                    TextButton(onClick = { scope.launch { graph.db.sources().delete(a, s.chatId, s.topicId); graph.db.videos().deleteSource(a, s.chatId, s.topicId); graph.refreshSourceSet() } }) { Text("Remove") }
                }
            }
        }
    }
    if (adding) AddSourceDialog(graph, onDismiss = { adding = false }, onPost = { c, m -> adding = false; onPost(c, m) })
}

@Composable
fun AddSourceDialog(graph: AppGraph, onDismiss: () -> Unit, onPost: (Long, Long) -> Unit) {
    val a by graph.accountId.collectAsState()
    val chats by graph.chats.list.collectAsState()
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var input by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<LinkResult?>(null) }
    var topicsFor by remember { mutableStateOf<ChatInfo?>(null) }
    var topics by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }
    var msg by remember { mutableStateOf<String?>(null) }

    suspend fun add(c: ChatInfo, topicId: Long = 0, topicName: String? = null) {
        val now = System.currentTimeMillis()
        graph.db.sources().upsert(
            Source(a, c.id, topicId, if (topicId != 0L) SourceType.TOPIC else c.type, if (topicName != null) "${c.title} \u203A $topicName" else c.title, c.username, null, false, false, dev.channelcinema.core.model.AccessState.OK, null, now, now).toEntity(),
        )
        graph.refreshSourceSet().join()
        msg = "Added ${c.title}"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Add source") },
        text = {
            Column {
                Row { FilterChip(tab == 0, { tab = 0 }, { Text("Your chats") }); Spacer(Modifier.width(8.dp)); FilterChip(tab == 1, { tab = 1 }, { Text("Link / @username") }) }
                msg?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                if (tab == 0) {
                    LazyColumn(Modifier.height(380.dp)) {
                        listOf(SourceType.CHANNEL to "Channels", SourceType.GROUP to "Groups", SourceType.PRIVATE to "Chats", SourceType.SAVED to "Saved").forEach { (t, label) ->
                            val group = chats.filter { it.type == t && !it.accessLost }
                            if (group.isNotEmpty()) {
                                item { Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                                items(group, key = { it.id }) { c ->
                                    Row(Modifier.fillMaxWidth().clickable {
                                        scope.launch {
                                            if (c.isForum) { topicsFor = c; topics = runCatching { graph.resolver.forumTopics(c.id) }.getOrDefault(emptyList()) } else add(c)
                                        }
                                    }.padding(vertical = 8.dp)) { Text(c.title, Modifier.weight(1f)); if (c.hasProtectedContent) Icon(Icons.Filled.Lock, "Protected", Modifier.size(16.dp)) }
                                }
                            }
                        }
                    }
                } else {
                    OutlinedTextField(input, { input = it }, label = { Text("@name, t.me link, invite or post link") }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = { scope.launch { result = graph.resolver.resolve(input) } }) { Text("Look up") }
                    when (val r = result) {
                        is LinkResult.ChatFound -> Row { Text("${r.info.title} (preview)", Modifier.weight(1f)); TextButton(onClick = { scope.launch { add(r.info) } }) { Text("Add") } }
                        is LinkResult.Invite -> Row { Text("${r.title} \u00B7 ${r.memberCount} members", Modifier.weight(1f)); TextButton(onClick = { scope.launch { val id = graph.resolver.join(r.link); graph.chats.chat(id)?.let { add(graph.chats.info(it)) } ?: run { msg = "Joined" } } }) { Text("Join") } }
                        is LinkResult.Post -> TextButton(onClick = { onPost(r.chatId, r.messageId) }) { Text("Open post") }
                        is LinkResult.Error -> Text(r.message, color = MaterialTheme.colorScheme.error)
                        null -> Unit
                    }
                }
            }
        },
    )
    topicsFor?.let { c ->
        AlertDialog(onDismissRequest = { topicsFor = null }, confirmButton = { TextButton(onClick = { topicsFor = null }) { Text("Close") } }, title = { Text(c.title) }, text = {
            LazyColumn {
                item { TextButton(onClick = { scope.launch { add(c); topicsFor = null } }) { Text("Whole group") } }
                items(topics) { (id, name) -> TextButton(onClick = { scope.launch { add(c, id.toLong(), name); topicsFor = null } }) { Text(name) } }
            }
        })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(graph: AppGraph, dest: Dest.Catalog, onBack: () -> Unit, onOpen: (VideoItem) -> Unit) {
    val a by graph.accountId.collectAsState()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(VideoSort.DATE_DESC) }
    var watched by remember { mutableStateOf(WatchedFilter.ALL) }
    var duration by remember { mutableStateOf<DurationBucket?>(null) }
    var ext by remember { mutableStateOf<String?>(null) }
    var sizeLabel by remember { mutableStateOf<String?>(null) }
    val (minSizeFilter, maxSizeFilter) = remember(sizeLabel) {
        when (sizeLabel) {
            "<100 MB" -> null to 100L * 1024 * 1024
            "100 MB–1 GB" -> 100L * 1024 * 1024 to 1024L * 1024 * 1024
            "1–2 GB" -> 1024L * 1024 * 1024 to 2L * 1024 * 1024 * 1024
            ">2 GB" -> 2L * 1024 * 1024 * 1024 to null
            else -> null to null
        }
    }
    var grid by remember { mutableStateOf(true) }
    var limit by remember { mutableStateOf(200) }
    var menu by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(setOf<Long>()) }

    val filter = VideoFilter(
        a, listOf(SourceRef(dest.chatId, dest.topicId)), query.ifBlank { null }, extensions = ext?.let { setOf(it) } ?: emptySet(),
        durations = duration?.let { setOf(it) } ?: emptySet(), watched = watched, sort = sort, limit = limit, includeHiddenSources = true,
        minSize = minSizeFilter, maxSize = maxSizeFilter,
    )
    val items by remember(filter) { graph.db.videos().observeQuery(VideoQueries.build(filter)).map { l -> l.map { it.toModel() } } }.collectAsState(emptyList())
    val sorted = remember(items, sort) { if (sort == VideoSort.NAME) items.sortedWith(compareBy(dev.channelcinema.core.model.NaturalSort) { it.title }) else items }
    val watchMap by graph.db.watch().observeForChat(a, dest.chatId).map { l -> l.associate { it.messageId to it.toModel() } }.collectAsState(emptyMap())
    val index by graph.db.sourceIndex().observe(a, dest.chatId, dest.topicId).collectAsState(null)
    val indexed by graph.db.videos().observeCount(a, dest.chatId, dest.topicId).collectAsState(0)
    var sponsored by remember { mutableStateOf<List<TdApi.SponsoredMessage>>(emptyList()) }
    val isChannel = remember { graph.chats.chat(dest.chatId)?.type.let { it is TdApi.ChatTypeSupergroup && it.isChannel } }

    DisposableEffect(dest.chatId) {
        scope.launch { runCatching { graph.td.send(TdApi.OpenChat(dest.chatId)) } }
        onDispose { graph.scope.launch { runCatching { graph.td.send(TdApi.CloseChat(dest.chatId)) } } }
    }
    LaunchedEffect(dest.chatId, dest.topicId) {
        launch {
            runCatching {
                graph.indexer.indexFirstPage(dest.chatId, dest.topicId)
                graph.indexer.refreshCounts(dest.chatId, dest.topicId)
                graph.indexer.backfill(dest.chatId, dest.topicId)
            }
        }
        if (isChannel) launch { sponsored = runCatching { graph.td.read(TdApi.GetChatSponsoredMessages(dest.chatId)).messages.orEmpty().toList() }.getOrDefault(emptyList()) }
        while (true) { delay(120_000); runCatching { graph.indexer.fetchNewer(dest.chatId, dest.topicId) } }
    }
    LaunchedEffect(sorted.take(30).map { it.messageId }) {
        delay(1000)
        val ids = sorted.take(30).map { it.messageId }.toLongArray()
        if (ids.isNotEmpty()) runCatching { graph.td.send(TdApi.ViewMessages(dest.chatId, ids, null, false)) }
        if (ids.isNotEmpty()) runCatching { graph.indexer.reconcile(dest.chatId, ids.toList()) }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text(if (selection.isEmpty()) dest.title else "${selection.size} selected", maxLines = 1) }, navigationIcon = {
            IconButton(onClick = { if (selection.isNotEmpty()) selection = emptySet() else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        }, actions = {
            if (selection.isNotEmpty()) {
                TextButton(onClick = { scope.launch { selection.forEach { m -> graph.markWatched(a, dest.chatId, m, true) }; selection = emptySet() } }) { Text("Mark watched") }
                TextButton(onClick = { scope.launch { graph.addToWatchLater(selection.map { dest.chatId to it }); selection = emptySet() } }) { Text("Watch Later") }
            } else {
                IconButton(onClick = { grid = !grid }) { Icon(if (grid) Icons.Filled.ViewList else Icons.Filled.ViewModule, "Toggle view") }
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.Star, "Sort and filter") }
                DropdownMenu(menu, { menu = false }) {
                    VideoSort.entries.forEach { s -> DropdownMenuItem(text = { Text("Sort: ${s.name.lowercase().replace('_', ' ')}") }, onClick = { sort = s; menu = false }) }
                    WatchedFilter.entries.forEach { f -> DropdownMenuItem(text = { Text("Show: ${f.name.lowercase()}") }, onClick = { watched = f; menu = false }) }
                    DropdownMenuItem(text = { Text("Duration: any") }, onClick = { duration = null; menu = false })
                    DurationBucket.entries.forEach { d -> DropdownMenuItem(text = { Text("Duration: ${d.name.lowercase()}") }, onClick = { duration = d; menu = false }) }
                    DropdownMenuItem(text = { Text("Type: any") }, onClick = { ext = null; menu = false })
                    listOf("mp4", "mkv", "webm", "avi", "mov").forEach { e -> DropdownMenuItem(text = { Text("Type: $e") }, onClick = { ext = e; menu = false }) }
                    DropdownMenuItem(text = { Text("Size: any") }, onClick = { sizeLabel = null; menu = false })
                    listOf("<100 MB", "100 MB–1 GB", "1–2 GB", ">2 GB").forEach { s -> DropdownMenuItem(text = { Text("Size: $s") }, onClick = { sizeLabel = s; menu = false }) }
                    DropdownMenuItem(text = { Text("Mark all watched") }, onClick = { menu = false; scope.launch { items.forEach { graph.markWatched(a, dest.chatId, it.messageId, true) } } })
                    DropdownMenuItem(text = { Text("Refresh") }, onClick = { menu = false; scope.launch { runCatching { graph.indexer.fetchNewer(dest.chatId, dest.topicId) } } })
                }
            }
        })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(query, { query = it }, label = { Text("Search this source") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            index?.let { ix ->
                val complete = ix.videoComplete && ix.docComplete
                Text(if (complete) "Fully indexed \u00B7 $indexed videos" else "Indexed $indexed of ~${ix.approxVideoCount + ix.approxDocCount}", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium)
            }
            val click: (VideoItem) -> Unit = { v -> if (selection.isNotEmpty()) selection = if (v.messageId in selection) selection - v.messageId else selection + v.messageId else onOpen(v) }
            if (grid) {
                LazyVerticalGrid(GridCells.Adaptive(170.dp), Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(sorted, key = { it.messageId }) { v -> VideoCard(graph, v, watchMap[v.messageId], v.messageId in selection, { click(v) }, { selection = selection + v.messageId }) }
                    sponsored.forEach { sm -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { SponsoredCard(graph, dest.chatId, sm) } }
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { if (items.size >= limit) TextButton(onClick = { limit += 200 }) { Text("Load more") } }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(sorted, key = { it.messageId }) { v -> VideoCard(graph, v, watchMap[v.messageId], v.messageId in selection, { click(v) }, { selection = selection + v.messageId }) }
                    items(sponsored) { sm -> SponsoredCard(graph, dest.chatId, sm) }
                    item { if (items.size >= limit) TextButton(onClick = { limit += 200 }) { Text("Load more") } }
                }
            }
        }
    }
}

@Composable
fun SponsoredCard(graph: AppGraph, chatId: Long, m: TdApi.SponsoredMessage) {
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(m.messageId) { runCatching { graph.td.send(TdApi.ViewMessages(chatId, longArrayOf(m.messageId), null, false)) } }
    var report by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable {
        scope.launch {
            runCatching { graph.td.send(TdApi.ClickChatSponsoredMessage(chatId, m.messageId, false, false)) }
            m.sponsor?.url?.takeIf { it.isNotBlank() }?.let { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(it))) }
        }
    }) {
        Column(Modifier.padding(12.dp)) {
            Row { Text("Sponsored", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f)); if (m.canBeReported) TextButton(onClick = { report = true }) { Text("\u22EF Report") } }
            Text(m.title.orEmpty(), style = MaterialTheme.typography.titleSmall)
            (m.content as? TdApi.MessageText)?.text?.text?.let { Text(it, maxLines = 4, overflow = TextOverflow.Ellipsis) }
            if (m.buttonText.isNotBlank()) Text(m.buttonText, color = MaterialTheme.colorScheme.primary)
        }
    }
    if (report) ReportSponsoredDialog(graph, chatId, m) { report = false }
}

@Composable
fun ReportSponsoredDialog(graph: AppGraph, chatId: Long, m: TdApi.SponsoredMessage, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf<List<TdApi.ReportOption>>(emptyList()) }
    var info by remember { mutableStateOf<String?>(null) }
    suspend fun report(opt: ByteArray) {
        when (val r = graph.td.send(TdApi.ReportChatSponsoredMessage(chatId, m.messageId, opt))) {
            is TdApi.ReportSponsoredResultOptionRequired -> options = r.options.toList()
            is TdApi.ReportSponsoredResultOk -> { info = "Thanks, reported."; }
            is TdApi.ReportSponsoredResultAdsHidden -> info = "Ads hidden."
            else -> info = "Done."
        }
    }
    LaunchedEffect(Unit) { runCatching { report(ByteArray(0)) } }
    AlertDialog(onDismissRequest = onDone, confirmButton = { TextButton(onClick = onDone) { Text("Close") } }, title = { Text("Report ad") }, text = {
        Column { info?.let { Text(it) }; options.forEach { o -> TextButton(onClick = { scope.launch { runCatching { report(o.id) } } }) { Text(o.text) } } }
    })
}
