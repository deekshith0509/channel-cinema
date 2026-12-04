package dev.channelcinema.core.telegram

import dev.channelcinema.core.model.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One TDLib client instance. Update callbacks run on TDLib's thread and are handed off immediately. */
class TdClient(
    private val scope: CoroutineScope,
    private val onFatal: (Throwable) -> Unit = {},
) : TdGateway {
    private val _updates = MutableSharedFlow<TdApi.Update>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.SUSPEND)
    override val updates: SharedFlow<TdApi.Update> = _updates

    private val _authState = MutableStateFlow<TdApi.AuthorizationState?>(null)
    override val authState: StateFlow<TdApi.AuthorizationState?> = _authState

    // Unlimited so the TDLib thread never blocks and no updateFile / updateAuthorizationState is ever dropped.
    private val inbox = Channel<TdApi.Update>(Channel.UNLIMITED)

    private val client: Client

    init {
        scope.launch { for (u in inbox) _updates.emit(u) }
        client = Client.create(
            { obj ->
                if (obj is TdApi.Update) {
                    if (obj is TdApi.UpdateAuthorizationState) _authState.value = obj.authorizationState
                    inbox.trySend(obj)
                }
            },
            { e -> onFatal(e) },
            { e -> onFatal(e) },
        )
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R : TdApi.Object> send(fn: TdApi.Function<R>): R = suspendCancellableCoroutine { cont ->
        client.send(
            fn,
            { obj ->
                when (obj) {
                    is TdApi.Error -> cont.resumeWithException(TdException(obj.code, obj.message))
                    else -> cont.resume(obj as R)
                }
            },
            { e -> if (cont.isActive) cont.resumeWithException(e) },
        )
    }

    fun close() {
        inbox.close()
    }

    companion object {
        /** Static, must run before the first client is created. */
        fun configureLogging(logFile: File?, debug: Boolean) {
            runCatching {
                Client.execute(TdApi.SetLogVerbosityLevel(if (debug) 2 else 1))
                if (logFile != null) {
                    logFile.parentFile?.mkdirs()
                    Client.execute(TdApi.SetLogStream(TdApi.LogStreamFile(logFile.absolutePath, 10L * 1024 * 1024, false)))
                }
            }
        }

        fun version(): String? = runCatching {
            Client.execute(TdApi.GetOption("version")).let { (it as? TdApi.OptionValueString)?.value }
        }.getOrNull()
    }
}
