package id.sukioffice.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Penjaga jalur mode "Satu agen" di ChatScreen: agen terpilih dicari dari
 * registry dengan fallback ke "mario" (ChatScreen.kt), jadi registry tidak
 * boleh kosong, ID harus unik, dan fallback itu harus selalu ada. Kalau
 * salah satu rusak, memilih agen bisa melempar NoSuchElementException dan
 * menutup aplikasi.
 */
class AgentRegistryTest {

    @Test
    fun registryHas20AgentsWithUniqueIds() {
        assertEquals(20, AgentRegistry.agents.size)
        assertEquals(
            AgentRegistry.agents.size,
            AgentRegistry.agents.map { it.id }.toSet().size
        )
    }

    @Test
    fun singleAgentFallbackExists() {
        // Persis pola fallback di ChatScreen dan ChatRepository.send.
        val fallback = AgentRegistry.agents.first { it.id == "mario" }
        assertEquals("Mario", fallback.name)
        val unknown = AgentRegistry.agents.find { it.id == "tidak-ada" } ?: fallback
        assertEquals("mario", unknown.id)
    }

    @Test
    fun everyAgentHasNameRoleAndKnownGroup() {
        val knownGroups = AgentRegistry.groups - "Semua Agen"
        AgentRegistry.agents.forEach { agent ->
            assertTrue(agent.name.isNotBlank())
            assertTrue(agent.role.isNotBlank())
            assertTrue(agent.group in knownGroups)
        }
        assertEquals(20, AgentRegistry.byGroup("Semua Agen").size)
    }
}
