package tech.stpnk.yamail

import android.Manifest
import android.app.*
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

class MailSyncJob : JobService() {
    private val worker = Executors.newSingleThreadExecutor()
    private var running: Future<*>? = null
    private val generation = AtomicInteger()

    override fun onStartJob(params: JobParameters): Boolean {
        val current = generation.incrementAndGet()
        running = worker.submit {
            var retry = false
            try {
                val storage = MailStorage(this)
                if (storage.notifications) {
                    for (account in storage.accounts()) {
                        if (current != generation.get()) break
                        try {
                            val (state, messages) = MailRepository(account).newMail(storage.state(account.id))
                            if (current != generation.get() || !storage.notifications || storage.accounts().none { it.id == account.id }) break
                            for (message in messages) notifyMessage(this, account, message)
                            storage.setState(account.id, state)
                        } catch (_: javax.mail.MessagingException) { retry = true }
                        catch (_: java.io.IOException) { retry = true }
                    }
                }
            } catch (_: java.security.GeneralSecurityException) { retry = false }
            finally { if (current == generation.get()) jobFinished(params, retry) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { generation.incrementAndGet(); running?.cancel(true); return true }
    override fun onDestroy() { generation.incrementAndGet(); worker.shutdownNow(); super.onDestroy() }

    companion object {
        private const val JOB_ID = 1001
        private const val CHANNEL = "new-mail"
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val storage = MailStorage(context)
            if (!storage.notifications || storage.accounts().isEmpty()) { scheduler.cancel(JOB_ID); return }
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, MailSyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
                .setPeriodic(15 * 60 * 1000L).setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
            check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) { "Android не разрешил запланировать проверку почты" }
        }

        fun notifyMessage(context: Context, account: MailAccount, message: MailSummary) {
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Новые письма", NotificationManager.IMPORTANCE_DEFAULT))
            val intent = Intent(context, MainActivity::class.java).apply {
                data = Uri.Builder().scheme("yamail").authority("message").appendPath(account.id)
                    .appendPath(message.ref.validity.toString()).appendPath(message.ref.uid.toString()).build()
                putExtra("account", account.id); putExtra("folder", message.ref.folder)
                putExtra("validity", message.ref.validity); putExtra("uid", message.ref.uid)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_mail)
                .setContentTitle(message.from).setContentText(message.subject).setSubText(account.email)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(pending).setAutoCancel(true)
                .setGroup(account.id).build()
            manager.notify(account.id + ":" + message.ref.folder + ":" + message.ref.validity, message.ref.uid.hashCode(), notification)
        }
    }
}
