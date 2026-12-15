package id.sukioffice.chat

import android.content.Context
import id.sukioffice.chat.data.AgentStore
import id.sukioffice.chat.data.SecureStore
import id.sukioffice.chat.data.McpBoardClient
import id.sukioffice.chat.data.ChatRepository
import id.sukioffice.chat.data.ExamStore
import id.sukioffice.chat.data.OwnerStore
import id.sukioffice.chat.data.RelayClient
import id.sukioffice.chat.data.RelayStore

class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    val agentStore: AgentStore = AgentStore(appContext)

    val secureStore: SecureStore = SecureStore(appContext)

    val mcpBoardClient: McpBoardClient = McpBoardClient()

    val relayStore: RelayStore = RelayStore(appContext)

    val ownerStore: OwnerStore = OwnerStore(appContext)

    val examStore: ExamStore = ExamStore(appContext)

    val relayClient: RelayClient = RelayClient().apply {
        // Identitas pengirim ke relay: label Owner (belum autentikasi server).
        senderNameProvider = { ownerStore.ownerName }
    }

    val chatRepository: ChatRepository =
        ChatRepository(appContext, agentStore, secureStore, relayClient, relayStore)
}
