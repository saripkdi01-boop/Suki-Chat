package id.sukioffice.chat

import android.content.Context
import id.sukioffice.chat.data.AgentStore
import id.sukioffice.chat.data.SecureStore
import id.sukioffice.chat.data.McpBoardClient
import id.sukioffice.chat.data.ChatRepository

class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    val agentStore: AgentStore = AgentStore(appContext)

    val secureStore: SecureStore = SecureStore(appContext)

    val mcpBoardClient: McpBoardClient = McpBoardClient()

    val chatRepository: ChatRepository = ChatRepository(appContext, agentStore, secureStore)
}
