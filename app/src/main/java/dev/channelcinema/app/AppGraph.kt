package dev.channelcinema.app

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import dev.channelcinema.core.database.AccountEntity
import dev.channelcinema.core.database.AppDatabase
import dev.channelcinema.core.database.ListEntity
import dev.channelcinema.core.database.SessionLogEntity
import dev.channelcinema.core.model.ListKind
import dev.channelcinema.core.model.LogRedactor
import dev.channelcinema.core.botengine.BotEngine
import dev.channelcinema.core.botengine.BotFileUpstream
import dev.channelcinema.core.playback.BotUpstreamProvider
import dev.channelcinema.core.playback.PlaybackCoordinator
import dev.channelcinema.core.playback.PlaybackSettings
import dev.channelcinema.core.playback.StreamService
import dev.channelcinema.core.streaming.StreamingConfig
import dev.channelcinema.core.database.SeriesRepository
import dev.channelcinema.core.sync.SavedMessagesSync
import dev.channelcinema.core.telegram.AuthManager
import dev.channelcinema.core.telegram.AuthUi
import dev.channelcinema.core.telegram.BotChannelSetup
import dev.channelcinema.core.telegram.BotDiscovery
import dev.channelcinema.core.telegram.DiscoveredBot
import dev.channelcinema.core.telegram.ChatCache
import dev.channelcinema.core.telegram.EligibilityChecker
import dev.channelcinema.core.telegram.Indexer
import dev.channelcinema.core.telegram.SourceResolver
import dev.channelcinema.core.telegram.TdClient
import dev.channelcinema.core.telegram.TdParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.Locale

class AppGraph(val app: Application, val slot: String = "main") {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = AppDatabase.create(app)
    private val vault = KeyVault(app)
    val prefs = app.getSharedPreferences("settings_$slot", Context.MODE_PRIVATE)
    val accountId = MutableStateFlow(0L)

    // ── Bot streaming ─────────────────────────────────────────────────────────
    val botSettings = BotSettings(vault, prefs)

    /** Live bot engine; null until the first token is added via [initBotEngine]. */
    @Volatile var botEngine: BotEngine? = null
        private set

    val botChannelSetup by lazy { BotChannelSetup(td) }
    private val botDiscovery by lazy { BotDiscovery(td) }

    /** Discovers all bots the user owns via BotFather. UI-driven; not cached here. */
    suspend fun discoverUserBots(): List<DiscoveredBot> = withContext(Dispatchers.IO) {
        android.util.Log.e("BotDiscovery", "discoverUserBots entered on IO")
        botDiscovery.discover()
    }

    /**
     * Creates (or reuses) the bot engine and adds [tokens] to its pool.
     * Returns the @usernames of every bot now live (addBot returns the username).
     * Safe to call multiple times; existing bots are not removed.
     */
    suspend fun initBotEngine(tokens: List<String>): List<String> = withContext(Dispatchers.IO) {
        val creds = creds.value ?: return@withContext emptyList()
        val sessionDir = File(app.noBackupFilesDir, "bots/$slot").also { it.mkdirs() }.absolutePath
        val engine = botEngine ?: BotEngine.create(creds.id, creds.hash, sessionDir).also { botEngine = it }
        tokens.mapNotNull { token -> runCatching { engine.addBot(token) }.getOrNull() }
    }

    /**
     * Creates the private cache channel, promotes all bots to admin, and stores the channel ID.
     * Requires bots to already be in [botSettings].
     */
    suspend fun setupBotChannel(): Long {
        val channelId = botChannelSetup.createCacheChannel()
        val tokens = botSettings.loadBotTokens()
        // addBot returns the @username; use those to promote bots in the channel
        val usernames = initBotEngine(tokens)
        botChannelSetup.addBots(channelId, usernames)
        botSettings.cacheChannelId = channelId
        botSettings.clearForwardCache()
        return channelId
    }

    private fun buildBotUpstreamProvider(): BotUpstreamProvider? {
        if (!botSettings.enabled) return null
        val channelId = botSettings.cacheChannelId
        if (channelId == 0L) return null
        val engine = botEngine ?: return null
        val rawChannelId = BotFileUpstream.toRawChannelId(channelId)

        return BotUpstreamProvider { file, chatId, messageId ->
            val cacheMessageId = botSettings.getCacheMessageId(chatId, messageId)
            if (cacheMessageId == null) {
                // Trigger async forward; this play falls back to TDLib
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        val fwdId = botChannelSetup.forwardForStreaming(channelId, chatId, messageId)
                        botSettings.setCacheMessageId(chatId, messageId, fwdId)
                    }
                }
                return@BotUpstreamProvider null
            }
            val cacheFile = File(app.noBackupFilesDir, "botcache/$cacheMessageId.bin")
            cacheFile.parentFile?.mkdirs()
            BotFileUpstream(
                engine = engine,
                channelId = rawChannelId,
                messageId = cacheMessageId,
                length = file.size,
                cacheFile = cacheFile,
                scope = scope,
            )
        }
    }

    /** Call after bot tokens or enabled state changes to rebuild the provider. */
    fun refreshBotProvider() {
        playback.botProvider = buildBotUpstreamProvider()
    }
    val logFile = File(app.noBackupFilesDir, "logs/app-session.log")

    // ── Storage management ────────────────────────────────────────────────────

    data class StorageStats(
        val tdlibMedia: Long,
        val tdlibDb: Long,
        val botSessions: Long,
        val botCache: Long,
        val logs: Long,
        val appCache: Long,
    ) {
        val total get() = tdlibMedia + tdlibDb + botSessions + botCache + logs + appCache
    }

    suspend fun storageStats(): StorageStats = withContext(Dispatchers.IO) {
        fun File.du(): Long = if (exists()) walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
        StorageStats(
            tdlibMedia = File(app.noBackupFilesDir, "tdlib/$slot/files").du(),
            tdlibDb = File(app.noBackupFilesDir, "tdlib/$slot/db").du(),
            botSessions = File(app.noBackupFilesDir, "bots/$slot").du(),
            botCache = File(app.noBackupFilesDir, "botcache").du(),
            logs = File(app.noBackupFilesDir, "logs").du(),
            appCache = app.cacheDir.du(),
        )
    }

    /** Deletes TDLib's local media buffer (temp downloads, cached videos). Re-fetched on next play. */
    suspend fun clearTdlibMedia() = withContext(Dispatchers.IO) {
        File(app.noBackupFilesDir, "tdlib/$slot/files").apply { deleteRecursively(); mkdirs() }
    }

    /** Deletes the bot forward-cache (pre-forwarded messages). Re-built on next play. */
    suspend fun clearBotCache() = withContext(Dispatchers.IO) {
        File(app.noBackupFilesDir, "botcache").apply { deleteRecursively(); mkdirs() }
        botSettings.clearForwardCache()
    }

    /** Deletes diagnostic logs and the app cache dir (thumbnails, sync scratch). */
    suspend fun clearAppLogs() = withContext(Dispatchers.IO) {
        File(app.noBackupFilesDir, "logs").apply { deleteRecursively(); mkdirs() }
        app.cacheDir.listFiles()?.filter { it.name != "sync" }?.forEach { it.deleteRecursively() }
    }

    data class ApiCreds(val id: Int, val hash: String)

    private fun loadCreds(): ApiCreds? =
        if (BuildConfig.TG_API_ID != 0 && BuildConfig.TG_API_HASH.isNotEmpty()) ApiCreds(BuildConfig.TG_API_ID, BuildConfig.TG_API_HASH)
        else vault.getSecret("api_id")?.toIntOrNull()?.let { id -> vault.getSecret("api_hash")?.let { ApiCreds(id, it) } }

    val creds = MutableStateFlow(loadCreds())
    val credsBuiltIn = BuildConfig.TG_API_ID != 0
    private var authStarted = false

    fun saveCreds(id: Int, hash: String) {
        vault.putSecret("api_id", id.toString())
        vault.putSecret("api_hash", hash)
        creds.value = ApiCreds(id, hash)
        startAuthIfReady()
    }

    /** TDLib takes its parameters once per process, so replacing credentials needs a restart. */
    fun forgetCreds() {
        vault.clearSecret("api_id")
        vault.clearSecret("api_hash")
    }

    private fun startAuthIfReady() {
        if (authStarted || creds.value == null) return
        authStarted = true
        auth.start()
    }

    init {
        TdClient.configureLogging(File(app.noBackupFilesDir, "logs/tdlib.log"), BuildConfig.DEBUG)
    }

    val td = TdClient(scope)
    val chats = ChatCache { accountId.value }
    val settings = PlaybackSettings().apply { wifiOnly = prefs.getBoolean("wifi_only", false) }
    val config = StreamingConfig()

    private fun params() = TdParams(
        useTestDc = BuildConfig.USE_TEST_DC,
        databaseDirectory = File(app.noBackupFilesDir, "tdlib/$slot/db").apply { mkdirs() }.absolutePath,
        filesDirectory = File(app.noBackupFilesDir, "tdlib/$slot/files").apply { mkdirs() }.absolutePath,
        encryptionKey = vault.databaseKey(slot),
        apiId = creds.value?.id ?: 0,
        apiHash = creds.value?.hash ?: "",
        languageCode = Locale.getDefault().language.ifEmpty { "en" },
        deviceModel = Build.MODEL,
        systemVersion = Build.VERSION.RELEASE,
        appVersion = BuildConfig.APP_VERSION,
    )

    val auth = AuthManager(td, ::params, scope, onLoggedOut = { wipeAfterLogout() })
    val indexer = Indexer(td, db, { accountId.value })
    val eligibility = EligibilityChecker(td)
    val resolver = SourceResolver(td, chats)
    val sync = SavedMessagesSync(td, db, { accountId.value }, slot, File(app.cacheDir, "sync/$slot"))
    val series = SeriesRepository(db)

    val connection = MutableStateFlow("Ready")
    val speedLimited = MutableStateFlow(false)

    private fun metered(): Boolean = app.getSystemService(ConnectivityManager::class.java).let { cm ->
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    val playback = PlaybackCoordinator(
        app, scope, td, db, eligibility, config, settings, ::metered, { accountId.value },
        logSink = { id, ev, d ->
            scope.launch {
                db.sessionLog().insert(SessionLogEntity(sessionId = id, at = System.currentTimeMillis(), event = ev, detailJson = LogRedactor.redact(d)))
                db.sessionLog().trim(2000)
            }
        },
    )

    private val sourceChats = MutableStateFlow<Set<Long>>(emptySet())

    fun start() {
        StreamService.Holder.coordinator = playback
        scheduleJanitor(app)
        // Resume bot engine if tokens were saved from a previous session.
        val savedTokens = botSettings.loadBotTokens()
        if (savedTokens.isNotEmpty()) {
            scope.launch { initBotEngine(savedTokens); refreshBotProvider() }
        }
        startAuthIfReady()
        scope.launch { td.updates.collect { u -> onUpdate(u) } }
        scope.launch {
            auth.ui.collect { ui ->
                if (ui is AuthUi.Ready && accountId.value == 0L) onReady()
            }
        }
        scope.launch { db.sources().observe(accountId.value).let { } }
    }

    private suspend fun onReady() {
        val me = td.send(TdApi.GetMe())
        accountId.value = me.id
        db.accounts().upsert(AccountEntity(me.id, slot, listOf(me.firstName, me.lastName).filter { it.isNotBlank() }.joinToString(" "), me.usernames?.activeUsernames?.firstOrNull(), System.currentTimeMillis(), System.currentTimeMillis()))
        if (db.lists().watchLater(me.id) == null) db.lists().insertList(ListEntity(accountId = me.id, name = "Watch Later", kind = ListKind.WATCH_LATER, createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()))
        chats.loadAll(td)
        td.send(TdApi.SetNetworkType(if (metered()) TdApi.NetworkTypeMobile() else TdApi.NetworkTypeWiFi()))
        playback.runCacheJanitor()
        db.sources().all(me.id).map { it.chatId }.toSet().let { sourceChats.value = it }
    }

    fun refreshSourceSet() = scope.launch { sourceChats.value = db.sources().all(accountId.value).map { it.chatId }.toSet() }

    private suspend fun onUpdate(u: TdApi.Update) {
        chats.onUpdate(u)
        when (u) {
            is TdApi.UpdateConnectionState -> connection.value = when (u.state) {
                is TdApi.ConnectionStateReady -> "Ready"
                is TdApi.ConnectionStateConnecting -> "Connecting\u2026"
                is TdApi.ConnectionStateUpdating -> "Updating\u2026"
                is TdApi.ConnectionStateWaitingForNetwork -> "Waiting for network\u2026"
                else -> "Connecting\u2026"
            }
            is TdApi.UpdateSpeedLimitNotification -> if (!u.isUpload) speedLimited.value = true
            else -> Unit
        }
        runCatching { indexer.onUpdate(u) { sourceChats.value.contains(it) } }
    }

    private suspend fun wipeAfterLogout() {
        playback.sessions.endAll(dev.channelcinema.core.model.EndReason.LOGGED_OUT)
        db.wipeAccount(accountId.value)
        File(app.noBackupFilesDir, "tdlib/$slot").deleteRecursively()
        vault.delete(slot)
        accountId.value = 0L
    }
}

class App : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val accountPrefs by lazy { getSharedPreferences("cc_accounts", MODE_PRIVATE) }

    private val graphMap = mutableMapOf<String, AppGraph>()
    private val _activeGraph = MutableStateFlow<AppGraph?>(null)
    val activeGraph: StateFlow<AppGraph?> = _activeGraph
    val graph: AppGraph get() = _activeGraph.value!!

    override fun onCreate() {
        super.onCreate()
        val slot = accountPrefs.getString("active_slot", "main") ?: "main"
        val g = AppGraph(this, slot)
        graphMap[slot] = g
        _activeGraph.value = g
        g.start()
    }

    fun knownSlots(): List<String> =
        (accountPrefs.getString("slots", "main") ?: "main").split(",").filter { it.isNotBlank() }

    private fun saveSlots(slots: List<String>) =
        accountPrefs.edit().putString("slots", slots.joinToString(",")).apply()

    fun addAccount() {
        val newSlot = "slot_${System.currentTimeMillis()}"
        saveSlots(knownSlots() + newSlot)
        switchTo(newSlot)
    }

    fun switchTo(slot: String) {
        if (slot == (_activeGraph.value?.slot)) return
        accountPrefs.edit().putString("active_slot", slot).apply()
        val g = graphMap.getOrPut(slot) { AppGraph(this, slot).also { it.start() } }
        _activeGraph.value = g
        StreamService.Holder.coordinator = g.playback
    }

    fun removeSlot(slot: String) {
        val remaining = knownSlots().filter { it != slot }.ifEmpty { return }
        saveSlots(remaining)
        appScope.launch {
            graphMap[slot]?.auth?.logOut()
            graphMap.remove(slot)
            if (slot == (_activeGraph.value?.slot)) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { switchTo(remaining.first()) }
            }
        }
    }
}
