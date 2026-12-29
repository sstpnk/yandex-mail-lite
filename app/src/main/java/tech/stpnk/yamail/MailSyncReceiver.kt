package tech.stpnk.yamail

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class MailSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        try { MailSyncJob.schedule(context) }
        catch (_: java.security.GeneralSecurityException) { /* Retry when the app can open its credential storage. */ }
        catch (_: IllegalStateException) { /* The next visible launch retries scheduling. */ }
    }
}
