package id.sukioffice.chat.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.relayDataStore by preferencesDataStore(name = "suki_relay")

/** Penyimpanan URL relay, terpisah dari AgentStore ("suki_chat"). */
class RelayStore(private val context: Context) {

    private object Keys {
        val RELAY_URL = stringPreferencesKey("relay_url")
    }

    /** Default "" = relay belum dikonfigurasi; chat tetap jalan langsung ke Jerouter. */
    val relayUrl: Flow<String> = context.relayDataStore.data.map { it[Keys.RELAY_URL] ?: "" }

    suspend fun setRelayUrl(v: String) = context.relayDataStore.edit { it[Keys.RELAY_URL] = v }
}
