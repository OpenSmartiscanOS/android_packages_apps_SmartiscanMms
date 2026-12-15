package org.smartiscan.mms

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

/** org.smartiscan.mms (P2.3): the messaging app of Smartiscan. */
class MmsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH))
    }

    companion object {
        const val CHANNEL_MESSAGES = "messages"
    }
}
