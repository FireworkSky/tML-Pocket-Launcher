package app.com.tmlpocket.feature.mods

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts an optional GitHub personal access token in Android Keystore. */
internal class GitHubTokenStore(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                        ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }
            .generateKey()
    }

    fun hasToken(): Boolean = synchronized(lock) { !preferences.getString(KEY_TOKEN, null).isNullOrBlank() }

    fun readToken(): String? = synchronized(lock) {
        val encoded = preferences.getString(KEY_TOKEN, null) ?: return@synchronized null
        runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.updateAAD(AAD)
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8).trim().takeIf(String::isNotEmpty)
        }.getOrElse { error ->
            if (error is AEADBadTagException ||
                error is KeyPermanentlyInvalidatedException ||
                error is IllegalArgumentException
            ) {
                clearToken()
            }
            null
        }
    }

    fun saveToken(rawToken: String) {
        val token = rawToken.trim()
        if (token.isEmpty()) {
            clearToken()
            return
        }
        require(token.length in 10..512 && token.none { it.isWhitespace() || it.code < 32 }) {
            "Invalid GitHub token format."
        }
        synchronized(lock) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(AAD)
            val bytes = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
            check(
                preferences.edit()
                    .putString(KEY_TOKEN, Base64.encodeToString(bytes, Base64.NO_WRAP))
                    .commit(),
            ) { "Could not save the GitHub token." }
        }
    }

    fun clearToken() {
        synchronized(lock) {
            preferences.edit().remove(KEY_TOKEN).commit()
        }
    }

    companion object {
        private const val PREFS_NAME = "github-credentials"
        private const val KEY_TOKEN = "pat"
        private const val ALIAS = "tml-github-pat-v1"
        private val AAD = "github-pat".toByteArray(Charsets.UTF_8)
    }
}
