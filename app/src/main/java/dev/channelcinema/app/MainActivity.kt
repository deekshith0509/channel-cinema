package dev.channelcinema.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.ImageVector
import dev.channelcinema.core.model.PlayerId
import androidx.compose.ui.unit.dp
import dev.channelcinema.core.database.toModel
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.players.PlayerOutcome
import dev.channelcinema.core.telegram.AuthUi
import kotlinx.coroutines.launch

sealed interface Dest {
    data class Catalog(val chatId: Long, val topicId: Long, val title: String) : Dest
    data class Details(val chatId: Long, val messageId: Long) : Dest
    data class Player(val sessionId: String, val uri: String, val item: VideoItem, val startMs: Long, val mime: String) : Dest
    data object TestLab : Dest
}

enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Filled.Home), Library("Library", Icons.Filled.VideoLibrary), Search("Search", Icons.Filled.Search),
    Lists("Lists", Icons.Filled.List), Settings("Settings", Icons.Filled.Settings)
}

class MainActivity : ComponentActivity() {
    private val graph get() = (application as App).graph
    private val prefs get() = graph.prefs

    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        handleResult(res.resultCode, res.data)
    }

    var externalInFlight by mutableStateOf<String?>(null)
        private set

    private fun savePending(item: VideoItem, player: PlayerId, sessionId: String) {
        prefs.edit().putString("pending", "${item.accountId}|${item.chatId}|${item.messageId}|${player.id}|$sessionId").apply()
        externalInFlight = sessionId
    }

    private fun handleResult(resultCode: Int, data: Intent?) {
        val p = prefs.getString("pending", null)?.split("|") ?: return
        prefs.edit().remove("pending").apply()
        externalInFlight = null
        val (acc, chat, msg, player, session) = p.let { listOf(it[0], it[1], it[2], it[3], it[4]) }
        graph.scope.launch {
            val item = graph.db.videos().get(acc.toLong(), chat.toLong(), msg.toLong())?.toModel() ?: return@launch
            val out = graph.playback.onExternalResult(item, PlayerId.fromId(player) ?: PlayerId.GENERIC, session, resultCode, data)
            val text = when (out) {
                is PlayerOutcome.Failed -> dev.channelcinema.core.model.AppError.PlayerReportedError(PlayerId.fromId(player) ?: PlayerId.GENERIC, out.code).message
                else -> null
            }
            if (text != null) runOnUiThread { Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show() }
        }
    }

    fun launchExternal(intent: Intent, item: VideoItem, player: PlayerId, sessionId: String) {
        savePending(item, player, sessionId)
        try {
            launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            try {
                launcher.launch(intent.setDataAndType(intent.data, "video/*"))
            } catch (_: ActivityNotFoundException) {
                externalInFlight = null
                Toast.makeText(this, "Couldn't open ${player.label}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        externalInFlight = prefs.getString("pending", null)?.split("|")?.getOrNull(4)
        setContent {
            val dark = isSystemInDarkTheme()
            val ctx = LocalContext.current
            val scheme = if (android.os.Build.VERSION.SDK_INT >= 31) {
                if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
            } else if (dark) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = scheme) { Root(graph, this) }
        }
    }
}

@Composable
fun Root(graph: AppGraph, host: MainActivity) {
    val auth by graph.auth.ui.collectAsState()
    val creds by graph.creds.collectAsState()
    if (creds == null) { CredentialsScreen(graph); return }
    var welcomed by remember { mutableStateOf(graph.prefs.getBoolean("welcomed", false)) }
    if (auth !is AuthUi.Ready) {
        if (!welcomed && auth is AuthUi.Phone) WelcomeScreen { graph.prefs.edit().putBoolean("welcomed", true).apply(); welcomed = true }
        else AuthScreen(graph)
        return
    }
    val account by graph.accountId.collectAsState()
    if (account == 0L) { Box(Modifier.fillMaxSize()) { Text("Loading\u2026", Modifier.padding(32.dp)) }; return }

    var tab by remember { mutableStateOf(Tab.Home) }
    var stack by remember { mutableStateOf(listOf<Dest>()) }
    fun push(d: Dest) { stack = stack + d }
    fun pop() { stack = stack.dropLast(1) }
    BackHandler(enabled = stack.isNotEmpty()) { pop() }

    val top = stack.lastOrNull()
    if (top is Dest.Player) {
        PlayerScreen(graph, top, onClose = { pop() }, onReplace = { stack = stack.dropLast(1) + it })
        return
    }
    Scaffold(
        bottomBar = {
            if (top == null) NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(selected = tab == t, onClick = { tab = t }, icon = { Icon(t.icon, contentDescription = t.label) }, label = { Text(t.label) })
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            ConnectionBanner(graph)
            SessionBar(graph)
            Box(Modifier.weight(1f)) {
                when (top) {
                    is Dest.Catalog -> CatalogScreen(graph, top, onBack = ::pop, onOpen = { push(Dest.Details(it.chatId, it.messageId)) })
                    is Dest.Details -> DetailsScreen(graph, host, top, onBack = ::pop, onPlayBuiltIn = { push(it) })
                    is Dest.TestLab -> TestLabScreen(graph, onBack = ::pop)
                    else -> when (tab) {
                        Tab.Home -> HomeScreen(graph, onOpen = { push(Dest.Details(it.chatId, it.messageId)) }, onSource = { push(Dest.Catalog(it.chatId, it.topicId, it.title)) })
                        Tab.Library -> LibraryScreen(graph, onSource = { push(Dest.Catalog(it.chatId, it.topicId, it.title)) }, onPost = { c, m -> push(Dest.Details(c, m)) })
                        Tab.Search -> SearchScreen(graph, onOpen = { push(Dest.Details(it.chatId, it.messageId)) })
                        Tab.Lists -> ListsScreen(graph, onOpen = { push(Dest.Details(it.chatId, it.messageId)) })
                        Tab.Settings -> SettingsScreen(graph, onTestLab = { push(Dest.TestLab) })
                    }
                }
            }
        }
    }
}
