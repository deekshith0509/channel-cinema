package dev.channelcinema.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 32 random bytes per slot, wrapped by an Android Keystore AES-GCM key and stored in private preferences. */
class KeyVault(context: Context) {
    private val prefs = context.getSharedPreferences("keyvault", Context.MODE_PRIVATE)

    private fun wrapKey(slot: String): SecretKey {
        val alias = "tgdb-$slot"
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
        )
        return gen.generateKey()
    }

    fun databaseKey(slot: String): ByteArray {
        prefs.getString(slot, null)?.let { stored ->
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, wrapKey(slot), GCMParameterSpec(128, raw.copyOfRange(0, 12))) }
            return c.doFinal(raw, 12, raw.size - 12)
        }
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey(slot)) }
        prefs.edit().putString(slot, Base64.encodeToString(c.iv + c.doFinal(key), Base64.NO_WRAP)).apply()
        return key
    }

    fun putSecret(name: String, value: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey("secrets")) }
        prefs.edit().putString("secret-$name", Base64.encodeToString(c.iv + c.doFinal(value.toByteArray()), Base64.NO_WRAP)).apply()
    }

    fun getSecret(name: String): String? {
        val stored = prefs.getString("secret-$name", null) ?: return null
        return runCatching {
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, wrapKey("secrets"), GCMParameterSpec(128, raw.copyOfRange(0, 12))) }
            String(c.doFinal(raw, 12, raw.size - 12))
        }.getOrNull()
    }

    fun clearSecret(name: String) = prefs.edit().remove("secret-$name").apply()

    fun delete(slot: String) {
        prefs.edit().remove(slot).apply()
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("tgdb-$slot") }
    }
}
