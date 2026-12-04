package dev.channelcinema.core.telegram

import dev.channelcinema.core.model.TdException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.drinkless.tdlib.TdApi

/** The only seam between app code and TDLib; the real implementation is [TdClient], tests use a fake. */
interface TdGateway {
    suspend fun <R : TdApi.Object> send(fn: TdApi.Function<R>): R
    val updates: SharedFlow<TdApi.Update>
    val authState: StateFlow<TdApi.AuthorizationState?>
}

/** Retries an idempotent read on FLOOD_WAIT (at most 3 times) and transient 5xx errors with backoff. */
suspend fun <R : TdApi.Object> TdGateway.read(fn: TdApi.Function<R>): R {
    var attempt = 0
    var backoff = 1000L
    while (true) {
        try {
            return send(fn)
        } catch (e: TdException) {
            val wait = e.floodWaitSeconds
            attempt++
            when {
                wait != null && attempt <= 3 -> delay(wait * 1000L + 200)
                e.code >= 500 && attempt <= 3 -> {
                    delay(backoff)
                    backoff = minOf(backoff * 2, 30_000L)
                }
                else -> throw e
            }
        }
    }
}
