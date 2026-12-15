package id.sukioffice.chat.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "suki_chat")

class AgentStore(private val context: Context) {

    private object Keys {
        val MASTER_ENABLED = booleanPreferencesKey("master_enabled")
        val BUBBLE_ENABLED = booleanPreferencesKey("bubble_enabled")
        val BASE_URL = stringPreferencesKey("base_url")
        val SELECTED_MODEL = stringPreferencesKey("selected_model")
        val CACHED_MODELS = stringPreferencesKey("cached_models")
        val A2A_ENABLED = booleanPreferencesKey("a2a_enabled")
        fun agent(id: String) = booleanPreferencesKey("agent_${id}_enabled")
        fun provider(id: String) = stringPreferencesKey("agent_${id}_provider")
        fun providerAccount(id: String) = stringPreferencesKey("agent_${id}_provider_account")
        fun providerConnected(id: String) = booleanPreferencesKey("agent_${id}_provider_connected")
    }

    /**
     * Identitas akun penyedia per agen: penyedia (Muse/Manus/Lainnya),
     * label akun penyedia (mis. email/nama akun, BUKAN kata sandi), dan
     * status terhubung menurut catatan Owner. Kata sandi penyedia tidak
     * pernah diminta atau disimpan aplikasi.
     */
    data class ProviderIdentity(
        val provider: String,
        val accountLabel: String,
        val connected: Boolean
    )

    val providerIdentities: Flow<Map<String, ProviderIdentity>> = prefs.map { p ->
        AgentRegistry.agents.associate { agent ->
            agent.id to ProviderIdentity(
                provider = p[Keys.provider(agent.id)] ?: agent.provider,
                accountLabel = p[Keys.providerAccount(agent.id)] ?: "",
                connected = p[Keys.providerConnected(agent.id)] ?: (agent.provider == Providers.MUSE)
            )
        }
    }

    suspend fun setProviderIdentity(id: String, identity: ProviderIdentity) =
        context.dataStore.edit { p ->
            p[Keys.provider(id)] = identity.provider
            p[Keys.providerAccount(id)] = identity.accountLabel.trim()
            p[Keys.providerConnected(id)] = identity.connected
        }

    private val prefs: Flow<Preferences> get() = context.dataStore.data

    val masterEnabled: Flow<Boolean> = prefs.map { it[Keys.MASTER_ENABLED] ?: true }
    val bubbleEnabled: Flow<Boolean> = prefs.map { it[Keys.BUBBLE_ENABLED] ?: false }
    val baseUrl: Flow<String> = prefs.map { it[Keys.BASE_URL] ?: DEFAULT_BASE_URL }
    val selectedModel: Flow<String> = prefs.map { it[Keys.SELECTED_MODEL] ?: DEFAULT_MODEL }

    // A2A (Agent2Agent v1.0.1, beta): bila hidup, chat dikirim lewat HTTP
    // JSON-RPC + SSE ke /a2a/<agen> di relay. Default MATI — WebSocket
    // tetap jalur utama. Relay juga harus A2A_ENABLED=true.
    val a2aEnabled: Flow<Boolean> = prefs.map { it[Keys.A2A_ENABLED] ?: false }

    // Daftar model terakhir yang berhasil dimuat dari GET /v1/models.
    // Disimpan lokal supaya pemilih model tetap bisa dipakai offline;
    // tombol "Muat daftar model" di Pengaturan memperbaruinya.
    val cachedModels: Flow<List<String>> = prefs.map {
        it[Keys.CACHED_MODELS]?.split("\n")?.filter { s -> s.isNotBlank() } ?: emptyList()
    }

    fun isAgentEnabled(id: String): Flow<Boolean> = prefs.map { it[Keys.agent(id)] ?: true }

    val allAgentStates: Flow<Map<String, Boolean>> =
        combine(AgentRegistry.agents.map { isAgentEnabled(it.id) }) { states ->
            AgentRegistry.agents.mapIndexed { i, agent -> agent.id to states[i] }.toMap()
        }

    suspend fun setMasterEnabled(v: Boolean) = context.dataStore.edit { it[Keys.MASTER_ENABLED] = v }

    suspend fun setBubbleEnabled(v: Boolean) = context.dataStore.edit { it[Keys.BUBBLE_ENABLED] = v }

    suspend fun setBaseUrl(v: String) = context.dataStore.edit { it[Keys.BASE_URL] = v }

    suspend fun setSelectedModel(v: String) = context.dataStore.edit { it[Keys.SELECTED_MODEL] = v }

    suspend fun setA2aEnabled(v: Boolean) = context.dataStore.edit { it[Keys.A2A_ENABLED] = v }

    suspend fun setCachedModels(v: List<String>) =
        context.dataStore.edit { it[Keys.CACHED_MODELS] = v.joinToString("\n") }

    suspend fun setAgentEnabled(id: String, v: Boolean) =
        context.dataStore.edit { it[Keys.agent(id)] = v }

    suspend fun setAllAgentsEnabled(v: Boolean) = context.dataStore.edit { p ->
        AgentRegistry.agents.forEach { p[Keys.agent(it.id)] = v }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://gateway.dahono.com"
        const val DEFAULT_MODEL = "dahono/auto"
    }
}
