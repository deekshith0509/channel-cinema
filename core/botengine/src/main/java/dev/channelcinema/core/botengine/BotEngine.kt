package dev.channelcinema.core.botengine

import tgfast.Engine
import tgfast.FileInfo
import tgfast.Tgfast

/**
 * Kotlin facade over the embedded Go bot engine (gomobile `tgfast` bindings). Runs the user's
 * Telegram bot pool in-process (no cloud) and serves file byte-ranges via round-robin
 * `upload.getFile`, exactly like EverythingSuckz/TG-FileStreamBot.
 *
 * gomobile type mapping: Go `int`/`int64` -> Java `long`, Go `int32` -> Java `int`; exported methods
 * that return `error` throw `java.lang.Exception`. All engine calls block and must run off the main
 * thread.
 */
class BotEngine private constructor(private val engine: Engine) {

    /** Number of bots currently loaded in the pool. */
    val botCount: Int get() = engine.botCount().toInt()

    /** Logs a bot in by token and adds it to the pool; returns its @username. Blocking. */
    @Throws(Exception::class)
    fun addBot(token: String): String = engine.addBot(token.trim())

    /** Resolves size/mime/name of a file at (channelId, messageId) in the cache channel. Blocking. */
    @Throws(Exception::class)
    fun resolveFile(channelId: Long, messageId: Long): FileInfo = engine.resolveFile(channelId, messageId)

    /**
     * Fetches [limit] bytes starting at [offset] via the next bot. [offset] and [limit] must be
     * 4096-aligned and [limit] must divide 1 MiB (the caller guarantees this). Blocking.
     */
    @Throws(Exception::class)
    fun readChunk(channelId: Long, messageId: Long, offset: Long, limit: Int): ByteArray =
        engine.readChunk(channelId, messageId, offset, limit)

    companion object {
        /**
         * Creates the engine. [sessionDir] must be an app-private writable directory for the
         * per-bot MTProto session databases.
         */
        fun create(apiId: Int, apiHash: String, sessionDir: String): BotEngine =
            BotEngine(Tgfast.newEngine(apiId.toLong(), apiHash, sessionDir))
    }
}
