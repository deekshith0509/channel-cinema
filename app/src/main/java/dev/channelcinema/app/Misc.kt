package dev.channelcinema.app

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import dev.channelcinema.core.database.ListEntity
import dev.channelcinema.core.database.VideoFilter
import dev.channelcinema.core.database.VideoQueries
import dev.channelcinema.core.database.toModel
import dev.channelcinema.core.model.ListKind
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.streaming.CachePolicy
import dev.channelcinema.core.streaming.Deadline
import dev.channelcinema.core.streaming.ReadMode
import dev.channelcinema.core.streaming.synthetic.SyntheticByteSource
import dev.channelcinema.core.transport.http.HttpStream
import dev.channelcinema.core.transport.http.LoopbackServer
import dev.channelcinema.core.transport.http.constantTimeEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

@Composable
fun SearchScreen(graph: AppGraph, onOpen: (VideoItem) -> Unit) {
    val a by graph.accountId.collectAsState()
    var q by remember { mutableStateOf("") }
    var serverResults by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val local by remember(q, a) { graph.db.videos().observeQuery(VideoQueries.build(VideoFilter(a, query = q.ifBlank { null }, limit = 300))).map { l -> l.map { it.toModel() } } }.collectAsState(emptyList())
    val sources by graph.db.sources().observe(a).collectAsState(emptyList())
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        OutlinedTextField(q, { q = it }, label = { Text("Search all sources") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (q.isNotBlank()) TextButton(onClick = {
            scope.launch {
                serverResults = sources.flatMap { s ->
                    runCatching {
                        graph.td.send(org.drinkless.tdlib.TdApi.SearchChatMessages(s.chatId, null, q, null, 0, 0, 30, org.drinkless.tdlib.TdApi.SearchMessagesFilterVideo())).messages.orEmpty()
                            .mapNotNull { dev.channelcinema.core.telegram.MessageClassifier.classify(a, it)?.item }
                    }.getOrDefault(emptyList())
                }
            }
        }) { Text("Search on Telegram") }
        val grouped = (local + serverResults.filter { s -> local.none { it.chatId == s.chatId && it.messageId == s.messageId } }).groupBy { it.chatId }
        LazyColumn {
            grouped.forEach { (chat, vids) ->
                item { Text(sources.firstOrNull { it.chatId == chat }?.title ?: "Chat $chat", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                items(vids, key = { "$chat:${it.messageId}" }) { v -> Text(v.title, Modifier.fillMaxWidth().clickable { onOpen(v) }.padding(vertical = 8.dp)) }
            }
        }
    }
}

@Composable
fun ListsScreen(graph: AppGraph, onOpen: (VideoItem) -> Unit) {
    val a by graph.accountId.collectAsState()
    val scope = rememberCoroutineScope()
    val lists by graph.db.lists().observeLists(a).collectAsState(emptyList())
    val queue by graph.db.queue().observeVideos(a).map { l -> l.map { it.toModel() } }.collectAsState(emptyList())
    val downloads by graph.db.downloads().observe(a).collectAsState(emptyList())
    var selected by remember { mutableStateOf<Long?>(null) }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val items by remember(selected) { selected?.let { graph.db.lists().observeVideos(it).map { l -> l.map { v -> v.toModel() } } } ?: kotlinx.coroutines.flow.flowOf(emptyList()) }.collectAsState(emptyList())
    LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                lists.forEach { l -> FilterChip(selected == l.id, { selected = l.id }, { Text(l.name) }) }
                FilterChip(false, { creating = true }, { Text("+ New") })
            }
        }
        selected?.let { id ->
            val l = lists.firstOrNull { it.id == id }
            item {
                if (l != null && l.kind == ListKind.CUSTOM) Row { TextButton(onClick = { scope.launch { graph.db.lists().deleteItemsOf(id); graph.db.lists().deleteList(id); selected = null } }) { Text("Delete list") } }
            }
            items(items, key = { it.messageId }) { v ->
                Row(Modifier.fillMaxWidth().clickable { onOpen(v) }.padding(vertical = 6.dp)) {
                    Text(v.title, Modifier.weight(1f))
                    TextButton(onClick = { scope.launch { graph.db.lists().removeItem(id, v.chatId, v.messageId) } }) { Text("Remove") }
                }
            }
        }
        item { Text("Queue", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium); if (queue.isNotEmpty()) TextButton(onClick = { scope.launch { graph.db.queue().clear(a) } }) { Text("Clear") } }
        items(queue, key = { "q${it.messageId}" }) { v -> Text(v.title, Modifier.fillMaxWidth().clickable { onOpen(v) }.padding(vertical = 6.dp)) }
        item { Text("Downloads", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium) }
        items(downloads, key = { "d${it.messageId}" }) { d ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text("${d.state.name.lowercase()} \u00B7 ${fmtSize(d.bytes)} / ${fmtSize(d.total)}", Modifier.weight(1f))
                TextButton(onClick = { scope.launch { runCatching { graph.td.send(org.drinkless.tdlib.TdApi.DeleteFile(d.fileId)) }; graph.db.downloads().delete(a, d.chatId, d.messageId) } }) { Text("Delete") }
            }
        }
    }
    if (creating) AlertDialog(onDismissRequest = { creating = false }, title = { Text("New playlist") }, text = { OutlinedTextField(name, { name = it }, singleLine = true) },
        confirmButton = { TextButton(onClick = { scope.launch { val now = System.currentTimeMillis(); graph.db.lists().insertList(ListEntity(accountId = a, name = name.ifBlank { "Playlist" }, kind = ListKind.CUSTOM, createdAt = now, updatedAt = now)); name = ""; creating = false } }) { Text("Create") } })
}

@Composable
fun SettingsScreen(graph: AppGraph, onTestLab: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var wifi by remember { mutableStateOf(graph.settings.wifiOnly) }
    var keep by remember { mutableStateOf(graph.settings.keepCacheMode == CachePolicy.Mode.KEEP) }
    var resumePrompt by remember { mutableStateOf(graph.prefs.getBoolean("resume_prompt", true)) }
    var honorStart by remember { mutableStateOf(graph.prefs.getBoolean("honor_start", true)) }
    var syncOn by remember { mutableStateOf(graph.prefs.getBoolean("sync", false)) }
    var syncMsg by remember { mutableStateOf("") }
    var confirmLogout by remember { mutableStateOf(false) }
    val tdVersion = remember { dev.channelcinema.core.telegram.TdClient.version() ?: "unknown" }
    @Composable fun Toggle(label: String, v: Boolean, f: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(v, f) }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("Streaming", style = MaterialTheme.typography.titleMedium)
        Toggle("Wi-Fi only", wifi) { wifi = it; graph.settings.wifiOnly = it; graph.prefs.edit().putBoolean("wifi_only", it).apply() }
        Toggle("Keep stream cache (24 h, 3 items, 2 GB)", keep) { keep = it; graph.settings.keepCacheMode = if (it) CachePolicy.Mode.KEEP else CachePolicy.Mode.DELETE_ON_STOP }
        Text("Playback", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        Toggle("Ask before resuming in built-in player", resumePrompt) { resumePrompt = it; graph.prefs.edit().putBoolean("resume_prompt", it).apply() }
        Toggle("Honor Telegram start time", honorStart) { honorStart = it; graph.prefs.edit().putBoolean("honor_start", it).apply() }
        var bgAudio by remember { mutableStateOf(graph.prefs.getBoolean("background_audio", false)) }
        Toggle("Keep audio playing when leaving the built-in player", bgAudio) { bgAudio = it; graph.prefs.edit().putBoolean("background_audio", it).apply() }
        OutlinedButton(onClick = { graph.prefs.edit().remove("default_player").apply() }) { Text("Reset default player") }
        Text("Sync (opt-in)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        Toggle("Sync through Saved Messages", syncOn) { syncOn = it; graph.prefs.edit().putBoolean("sync", it).apply() }
        if (syncOn) {
            Text("Stored as a file in your Saved Messages; visible in other Telegram apps; delete it there to remove it.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { scope.launch { syncMsg = runCatching { "Synced ${graph.sync.syncNow()} items" }.getOrElse { "Sync failed: ${it.message}" } } }) { Text("Sync now") }
            Text(syncMsg)
        }
        // ── Bot Streaming ─────────────────────────────────────────────────────
        Text("Bot Streaming", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        Text(
            "Runs your own Telegram bots on-device for faster streaming. No external server.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )

        var botEnabled by remember { mutableStateOf(graph.botSettings.enabled) }
        var botTokens by remember { mutableStateOf(graph.botSettings.loadBotTokens()) }
        var botStatus by remember { mutableStateOf("") }
        val channelReady = graph.botSettings.cacheChannelId != 0L

        // Auto-discovery state
        var discovering by remember { mutableStateOf(false) }
        // Keep screen on while discovery is running so the OS hibernation timer can't fire and
        // SIGSTOP-freeze the process mid-coroutine, causing withTimeout to expire on wall-clock.
        val view = LocalView.current
        LaunchedEffect(discovering) { view.keepScreenOn = discovering }
        var discovered by remember { mutableStateOf<List<dev.channelcinema.core.telegram.DiscoveredBot>>(emptyList()) }
        // Tokens selected in the discovery picker (by token string)
        var selectedForAdd by remember { mutableStateOf<Set<String>>(emptySet()) }
        var showPicker by remember { mutableStateOf(false) }

        Toggle("Use bot streaming", botEnabled) {
            botEnabled = it
            graph.botSettings.enabled = it
            graph.refreshBotProvider()
        }

        // Primary action: auto-discover bots owned by this Telegram account
        Button(
            onClick = {
                discovering = true
                botStatus = "Contacting @BotFather…"
                scope.launch {
                    android.util.Log.e("BotDiscovery", "onClick → calling discoverUserBots")
                    val result = runCatching { graph.discoverUserBots() }
                    discovering = false
                    result.onSuccess { bots ->
                        android.util.Log.e("BotDiscovery", "success: ${bots.size} bots")
                        if (bots.isEmpty()) {
                            botStatus = "No bots found. Create one at @BotFather first."
                        } else {
                            discovered = bots
                            // Pre-select bots not already added
                            val existing = botTokens.toSet()
                            selectedForAdd = bots.filter { it.token !in existing }.map { it.token }.toSet()
                            showPicker = true
                            botStatus = ""
                        }
                    }.onFailure {
                        android.util.Log.e("BotDiscovery", "discovery failed", it)
                        botStatus = "Discovery failed: ${it.javaClass.simpleName}: ${it.message}"
                    }
                }
            },
            enabled = !discovering,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (discovering) "Discovering…" else "Auto-discover my bots") }

        // Bot picker dialog
        if (showPicker && discovered.isNotEmpty()) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showPicker = false },
                title = { Text("Your bots") },
                text = {
                    androidx.compose.foundation.lazy.LazyColumn {
                        items(discovered.size) { i ->
                            val bot = discovered[i]
                            val alreadyAdded = bot.token in botTokens
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            ) {
                                androidx.compose.material3.Checkbox(
                                    checked = alreadyAdded || bot.token in selectedForAdd,
                                    enabled = !alreadyAdded,
                                    onCheckedChange = { checked ->
                                        selectedForAdd = if (checked) selectedForAdd + bot.token
                                        else selectedForAdd - bot.token
                                    },
                                )
                                androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                                    Text("@${bot.username}", style = MaterialTheme.typography.bodyMedium)
                                    if (alreadyAdded) Text("already added", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showPicker = false
                        val toAdd = discovered.filter { it.token in selectedForAdd && it.token !in botTokens }
                        if (toAdd.isEmpty()) return@TextButton
                        val newTokens = (botTokens + toAdd.map { it.token }).distinct()
                        botTokens = newTokens
                        graph.botSettings.saveBotTokens(newTokens)
                        botStatus = "Connecting ${toAdd.size} bot(s)…"
                        scope.launch {
                            val usernames = graph.initBotEngine(toAdd.map { it.token })
                            graph.refreshBotProvider()
                            botStatus = "${usernames.size} bot(s) live"
                        }
                    }) { Text("Add selected") }
                },
                dismissButton = { TextButton(onClick = { showPicker = false }) { Text("Cancel") } },
            )
        }

        // Active bot list
        if (botTokens.isNotEmpty()) {
            val usernameByToken = discovered.associate { it.token to it.username }
            botTokens.forEach { token ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    val label = usernameByToken[token]?.let { "@$it" } ?: "…${token.takeLast(10)}"
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        val updated = botTokens.filter { it != token }
                        botTokens = updated
                        graph.botSettings.saveBotTokens(updated)
                    }) { Text("Remove") }
                }
            }
        }
        OutlinedButton(
            onClick = {
                botStatus = "Setting up cache channel…"
                scope.launch {
                    botStatus = runCatching {
                        val id = graph.setupBotChannel()
                        "Cache channel ready (id $id)"
                    }.getOrElse { "Setup failed: ${it.message}" }
                }
            },
            enabled = botTokens.isNotEmpty(),
        ) { Text(if (channelReady) "Re-create cache channel" else "Create cache channel") }
        if (channelReady) Text("Cache channel configured.", style = MaterialTheme.typography.bodySmall)
        if (botStatus.isNotEmpty()) Text(botStatus, style = MaterialTheme.typography.bodySmall)

        // ── Storage ──────────────────────────────────────────────────────────
        Text("Storage", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        var storageStats by remember { mutableStateOf<AppGraph.StorageStats?>(null) }
        var clearingStorage by remember { mutableStateOf(false) }
        fun reloadStats() { scope.launch { storageStats = graph.storageStats() } }
        LaunchedEffect(Unit) { reloadStats() }
        val ss = storageStats
        if (ss == null) {
            Text("Calculating…", style = MaterialTheme.typography.bodySmall)
        } else {
            StorageRow("TDLib streaming buffer", "Video data buffered by TDLib during playback. Re-fetched on next play — safe to clear.", ss.tdlibMedia, !clearingStorage) {
                clearingStorage = true; scope.launch { graph.clearTdlibMedia(); reloadStats(); clearingStorage = false }
            }
            StorageRow("TDLib session database", "Account auth + message index. Do not clear — requires re-login.", ss.tdlibDb, false) {}
            StorageRow("Bot sessions", "One TDLib session per bot token. Grows once then stays constant.", ss.botSessions, false) {}
            StorageRow("Bot forward cache", "Messages forwarded to your cache channel for bot-accelerated streaming.", ss.botCache, !clearingStorage) {
                clearingStorage = true; scope.launch { graph.clearBotCache(); reloadStats(); clearingStorage = false }
            }
            StorageRow("Logs & app cache", "Redacted diagnostic logs, thumbnail cache, sync scratch.", ss.logs + ss.appCache, !clearingStorage) {
                clearingStorage = true; scope.launch { graph.clearAppLogs(); reloadStats(); clearingStorage = false }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Total on-device", style = MaterialTheme.typography.bodyMedium)
                Text(fmtSize(ss.total), style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedButton(
                onClick = {
                    clearingStorage = true
                    scope.launch { graph.clearTdlibMedia(); graph.clearBotCache(); graph.clearAppLogs(); reloadStats(); clearingStorage = false }
                },
                enabled = !clearingStorage,
                modifier = Modifier.padding(top = 4.dp),
            ) { Text(if (clearingStorage) "Clearing…" else "Clear all media caches") }
        }

        Text("Diagnostics", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        OutlinedButton(onClick = onTestLab) { Text("Test Lab") }
        OutlinedButton(onClick = {
            scope.launch {
                val rows = graph.db.sessionLog().recent(2000)
                val f = java.io.File(ctx.cacheDir, "session-log.txt").apply { writeText(rows.joinToString("\n") { dev.channelcinema.core.model.LogRedactor.redact("${it.at} ${it.sessionId} ${it.event} ${it.detailJson}") }) }
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export log"))
            }
        }) { Text("Export redacted logs") }
        Text("Account", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        Button(onClick = { confirmLogout = true }) { Text("Log out and wipe data") }
        Text("About", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        Text("Channel Cinema ${BuildConfig.APP_VERSION} \u00B7 TDLib $tdVersion")
        Text("Unofficial app; uses the Telegram API.", style = MaterialTheme.typography.bodySmall)
    }
    if (confirmLogout) AlertDialog(onDismissRequest = { confirmLogout = false }, title = { Text("Log out?") }, text = { Text("All local data for this account will be deleted. Restart the app to log in again.") },
        confirmButton = { TextButton(onClick = { confirmLogout = false; scope.launch { graph.auth.logOut() } }) { Text("Log out") } },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } })
}

@Composable
private fun StorageRow(label: String, description: String, bytes: Long, canClear: Boolean, onClear: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(fmtSize(bytes), style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(description, Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall)
            if (canClear) TextButton(onClick = onClear, modifier = Modifier.padding(0.dp)) { Text("Clear") }
        }
    }
}

private class SynthStream(override val sessionId: String, val src: SyntheticByteSource) : HttpStream {
    override val length get() = src.length
    override val mimeType = "video/x-matroska"
    override val displayName = "t.mkv"
    override val etag = "t-${src.length}"
    override val lastModifiedMs = 0L
    override fun authorize(token: String) = constantTimeEquals(token, "tok")
    override fun openReader() = SyntheticByteSource(src.length)
    override fun log(event: String, detail: String) {}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestLabScreen(graph: AppGraph, onBack: () -> Unit) {
    val results = remember { mutableStateListOf<Triple<String, String, String>>() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    fun add(name: String, ok: Boolean?, detail: String = "") { results += Triple(name, when (ok) { true -> "PASS"; false -> "FAIL"; null -> "NOT RUN" }, detail) }
    Scaffold(topBar = { TopAppBar(title = { Text("Test Lab") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState())) {
            Button(onClick = {
                results.clear()
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val src = SyntheticByteSource(6_000_000_000L)
                        val server = LoopbackServer({ if (it == "s") SynthStream("s", src) else null })
                        val port = server.start()
                        fun get(path: String, range: String? = null, method: String = "GET"): Triple<Int, Map<String, List<String>>, ByteArray> {
                            val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
                            c.requestMethod = method; range?.let { c.setRequestProperty("Range", it) }
                            val code = c.responseCode
                            val body = if (method == "HEAD") ByteArray(0) else (if (code < 400) c.inputStream else c.errorStream)?.readBytes() ?: ByteArray(0)
                            return Triple(code, c.headerFields, body)
                        }
                        val p = "/v1/s/tok/t.mkv"
                        runCatching { val r = get(p, method = "HEAD"); add("HTTP HEAD", r.first == 200 && r.second["Content-Length"]?.first() == "6000000000", "status ${r.first}") }.onFailure { add("HTTP HEAD", false, it.toString()) }
                        for (off in listOf(0L, Int.MAX_VALUE.toLong(), 4_294_967_301L, 6_000_000_000L - 16)) {
                            runCatching {
                                val end = minOf(off + 15, 5_999_999_999L)
                                val r = get(p, "bytes=$off-$end")
                                val exp = ByteArray((end - off + 1).toInt()).also { SyntheticByteSource.fill(off, it, 0, it.size) }
                                add("HTTP range @$off (>4 GB)", r.first == 206 && r.third.contentEquals(exp), "status ${r.first}")
                            }.onFailure { add("HTTP range @$off", false, it.toString()) }
                        }
                        runCatching { add("HTTP suffix range", get(p, "bytes=-10").first == 206) }.onFailure { add("HTTP suffix range", false, it.toString()) }
                        runCatching { add("HTTP 416", get(p, "bytes=6000000000-").first == 416) }.onFailure { add("HTTP 416", false, it.toString()) }
                        runCatching { add("HTTP multi-range -> 200", get(p, "bytes=0-1,5-6", method = "HEAD").first == 200) }.onFailure { add("HTTP multi-range", false, it.toString()) }
                        runCatching { add("HTTP bad token -> 404", get("/v1/s/bad/t.mkv").first == 404) }.onFailure { add("HTTP bad token", false, it.toString()) }
                        runCatching { val c = URL("http://127.0.0.1:$port$p").openConnection() as HttpURLConnection; c.requestMethod = "POST"; c.doOutput = true; c.outputStream.write(1); add("HTTP POST -> 405", c.responseCode == 405) }.onFailure { add("HTTP POST", false, it.toString()) }
                        server.stop()
                    }
                    add("Provider / proxy descriptor", null, "needs a device session; run an external play")
                    add("Built-in first frame / seek", null, "needs a device")
                    add("Telegram suites B, players C, lifecycle D, network E", null, "guided; not automated here")
                }
            }) { Text("Run transport suite") }
            results.forEach { (n, r, d) -> Text("$r  $n  $d", color = if (r == "FAIL") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
            if (results.isNotEmpty()) OutlinedButton(onClick = {
                val md = buildString {
                    appendLine("# Test Lab report"); appendLine("Device: ${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE}")
                    appendLine("| Check | Result | Details |"); appendLine("|---|---|---|")
                    results.forEach { appendLine("| ${it.first} | ${it.second} | ${it.third} |") }
                }
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/markdown").putExtra(Intent.EXTRA_TEXT, md), "Export report"))
            }) { Text("Export report") }
        }
    }
}
