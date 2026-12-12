package id.sukioffice.chat

import android.content.Context
import id.sukioffice.chat.data.AgentStore
import id.sukioffice.chat.data.SecureStore
import id.sukioffice.chat.data.McpBoardClient
import id.sukioffice.chat.data.ChatRepository
import id.sukioffice.chat.data.RelayClient
import id.sukioffice.chat.data.RelayStore

class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    val agentStore: AgentStore = AgentStore(appContext)

    val secureStore: SecureStore = SecureStore(appContext)

    val mcpBoardClient: McpBoardClient = McpBoardClient()

    val relayStore: RelayStore = RelayStore(appContext)

    val relayClient: RelayClient = RelayClient()

    val chatRepository: ChatRepository =
        ChatRepository(appContext, agentStore, secureStore, relayClient, relayStore)
}
