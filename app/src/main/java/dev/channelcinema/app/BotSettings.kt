package dev.channelcinema.app

import android.content.SharedPreferences

/**
 * Persistent settings for the embedded bot streaming engine.
 *
 * Bot tokens are stored encrypted via [KeyVault] (AES-GCM, Android Keystore).
 * Channel ID and the forward-cache mapping live in [SharedPreferences] (non-sensitive).
 */
class BotSettings(private val vault: KeyVault, private val prefs: SharedPreferences) {

    /** Whether bot-accelerated streaming is active for playback. */
    var enabled: Boolean
        get() = prefs.getBoolean("bot_enabled", false)
        set(v) { prefs.edit().putBoolean("bot_enabled", v).apply() }

    /**
     * Raw MTProto channel ID of the private cache channel created by [BotSetup].
     * Stored as a [Long]; 0 means not yet configured.
     */
    var cacheChannelId: Long
        get() = prefs.getLong("bot_cache_channel", 0L)
        set(v) { prefs.edit().putLong("bot_cache_channel", v).apply() }

    /** Bot tokens (newline-separated, stored encrypted). */
    fun saveBotTokens(tokens: List<String>) {
        vault.putSecret("bot_tokens", tokens.joinToString("\n"))
    }

    fun loadBotTokens(): List<String> =
        vault.getSecret("bot_tokens")?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()

    fun clearBotTokens() = vault.clearSecret("bot_tokens")

    // ── Forward cache ─────────────────────────────────────────────────────────
    // Maps (original chatId + messageId) → forwarded message ID in the cache channel.
    // Avoids re-forwarding the same video every time it is played.

    private fun forwardKey(chatId: Long, messageId: Long) = "bfwd_${chatId}_${messageId}"

    fun getCacheMessageId(chatId: Long, messageId: Long): Long? =
        prefs.getLong(forwardKey(chatId, messageId), 0L).takeIf { it != 0L }

    fun setCacheMessageId(chatId: Long, messageId: Long, cacheMessageId: Long) {
        prefs.edit().putLong(forwardKey(chatId, messageId), cacheMessageId).apply()
    }

    /** Clears all forwarded-message mappings (e.g. when the cache channel is recreated). */
    fun clearForwardCache() {
        prefs.edit().apply {
            prefs.all.keys.filter { it.startsWith("bfwd_") }.forEach { remove(it) }
        }.apply()
    }
}
