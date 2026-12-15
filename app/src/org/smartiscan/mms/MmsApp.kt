package org.smartiscan.mms

import android.app.Application
import android.database.ContentObserver
import android.net.Uri
import android.provider.ContactsContract
import org.smartiscan.mms.data.MmsDb
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.transaction.MmsFileProvider
import org.smartiscan.mms.transaction.Notifier
import org.smartiscan.mms.transaction.SendCoordinator
import org.smartiscan.mms.ui.Ui

/** org.smartiscan.mms (P2.3): the messaging app of Smartiscan. */
class MmsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        MmsDb.get(this)
        SendCoordinator.recover(this)
        SendCoordinator.background { MmsFileProvider.clean(this) }
        contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, object : ContentObserver(Ui.main) {
            override fun onChange(selfChange: Boolean) { Names.invalidate() }
        })
    }

    companion object {
        /** The conversation list is in front (no pop-up then). */
        @Volatile var listFront = false
        /** Thread of the conversation page in front, 0 for none. */
        @Volatile var frontThread = 0L
    }
}
