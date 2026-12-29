package tech.stpnk.yamail

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobScheduler
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MailSyncSchedulingTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val scheduler get() = context.getSystemService(JobScheduler::class.java)
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    @Before fun reset() { scheduler.cancelAll(); manager.cancelAll(); shadowOf(manager).setNotificationsEnabled(true) }
    @Test fun startupRestoresAMissingPeriodicPersistedJob() {
        MailSyncJob.ensureScheduled(context, true, true)
        val first = scheduler.getPendingJob(1001)!!
        assertTrue(first.isPersisted); assertTrue(first.isPeriodic); assertEquals(900_000L, first.intervalMillis)
        scheduler.cancel(1001); MailSyncJob.ensureScheduled(context, true, true)
        assertNotNull(scheduler.getPendingJob(1001)); assertNotSame(first, scheduler.getPendingJob(1001))
    }
    @Test fun repeatedLaunchDoesNotResetTheExistingPeriodicWindow() {
        MailSyncJob.ensureScheduled(context, true, true); val first = scheduler.getPendingJob(1001)
        repeat(5) { MailSyncJob.ensureScheduled(context, true, true) }
        assertSame(first, scheduler.getPendingJob(1001)); assertEquals(1, scheduler.allPendingJobs.size)
    }
    @Test fun disabledOrSignedOutAccountsCancelTheJob() {
        MailSyncJob.ensureScheduled(context, true, true); MailSyncJob.ensureScheduled(context, false, true)
        assertNull(scheduler.getPendingJob(1001))
        MailSyncJob.ensureScheduled(context, true, true); MailSyncJob.ensureScheduled(context, true, false)
        assertNull(scheduler.getPendingJob(1001))
    }
    @Test fun blockedAppAndChannelRefusePostingInsteadOfReportingSuccess() {
        val a = MailAccount("a", "a@example.invalid")
        val m = MailSummary(MailRef("in", "message"), "Sender", "Subject", 1, true, false, false)
        shadowOf(manager).setNotificationsEnabled(false); assertFalse(MailSyncJob.notifyMessage(context, a, m))
        shadowOf(manager).setNotificationsEnabled(true)
        manager.createNotificationChannel(NotificationChannel("new-mail", "New mail", NotificationManager.IMPORTANCE_NONE))
        assertFalse(MailSyncJob.notifyMessage(context, a, m)); assertTrue(manager.activeNotifications.isEmpty())
    }
    @Test fun successfulNotificationHasItsOwnAccountAndMessageDestination() {
        val a = MailAccount("a", "a@example.invalid")
        val m = MailSummary(MailRef("in", "message"), "Sender", "Subject", 1, true, false, false)
        assertTrue(MailSyncJob.notifyMessage(context, a, m))
        val notice = manager.activeNotifications.single()
        assertEquals("a:in", notice.tag)
        val intent = shadowOf(notice.notification.contentIntent).savedIntent
        assertEquals("a", intent.getStringExtra("account")); assertEquals("message", intent.getStringExtra("mid"))
    }
}
