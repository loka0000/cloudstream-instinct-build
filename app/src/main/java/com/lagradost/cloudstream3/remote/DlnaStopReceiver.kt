package com.lagradost.cloudstream3.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The Stop action on the DLNA notification, which has to work with the app in the background. */
class DlnaStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DlnaNotification.ACTION_STOP) return
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                DlnaRemote.stop()
                DlnaNotification.cancel(appContext)
            } finally {
                pending.finish()
            }
        }
    }
}
