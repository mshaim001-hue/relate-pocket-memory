package dev.underdot.pocketmemory.relay

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

data class SavedRelay(
    val url: String,
    val token: String,
    val wanted: Boolean,
) {
    /** True after the owner connected and left a token. Disconnect clears [wanted]. */
    fun canReconnect(): Boolean = token.isNotBlank() && url.isNotBlank() && wanted
}

/**
 * Relay URL and phone token. The token is stored with EncryptedSharedPreferences
 * and is not written to logs.
 */
class RelaySettingsStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences? = open(appContext)

    fun read(): SavedRelay {
        val storedUrl = prefs?.getString(KEY_URL, null).orEmpty()
        return SavedRelay(
            url = storedUrl.ifBlank { DEFAULT_URL },
            token = prefs?.getString(KEY_TOKEN, null).orEmpty(),
            wanted = prefs?.getBoolean(KEY_WANTED, false) ?: false,
        )
    }

    fun write(url: String, token: String, wanted: Boolean) {
        val editor = prefs?.edit() ?: error("Encrypted settings are unavailable.")
        editor
            .putString(KEY_URL, url.trim().ifBlank { DEFAULT_URL })
            .putString(KEY_TOKEN, token)
            .putBoolean(KEY_WANTED, wanted)
            .apply()
    }

    private fun open(context: Context): SharedPreferences? = try {
        val master = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            FILE,
            master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (t: Throwable) {
        Log.e(TAG, "Encrypted settings could not be opened", t)
        null
    }

    companion object {
        const val DEFAULT_URL = "https://pocket-memory-relay.last-chamber-idos.workers.dev"
        private const val FILE = "pocket_relay"
        private const val KEY_URL = "relay_url"
        private const val KEY_TOKEN = "phone_token"
        private const val KEY_WANTED = "keep_connected"
        private const val TAG = "PocketMemory"
    }
}
