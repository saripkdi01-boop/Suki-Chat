package id.sukioffice.chat

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class SukiChatApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Suki Chat",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Kanal notifikasi bubble Suki Chat"
            setShowBadge(true)
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "suki_bubble"
    }
}
