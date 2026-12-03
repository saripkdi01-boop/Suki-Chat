package id.sukioffice.chat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import id.sukioffice.chat.bubble.BubbleService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val app = context.applicationContext as? SukiChatApp ?: return

        // DataStore dibaca sinkron karena receiver harus selesai sebelum proses boleh dimatikan.
        val bubbleEnabled = runBlocking {
            try {
                app.container.agentStore.bubbleEnabled.first()
            } catch (e: Exception) {
                false
            }
        }
        if (!bubbleEnabled) return

        val serviceIntent = Intent(context, BubbleService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(serviceIntent)
        } else {
            context.startService(serviceIntent)
        }
    }
}
