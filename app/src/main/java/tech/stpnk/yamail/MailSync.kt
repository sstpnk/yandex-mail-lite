package tech.stpnk.yamail

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.GeneralSecurityException

internal enum class SyncProblem { PERMISSION, SESSION, NETWORK, STORAGE, RESPONSE }
internal data class MailSyncReport(val at: Long, val checked: Int = 0, val found: Int = 0, val posted: Int = 0,
                                   val baselines: Int = 0, val problems: Set<SyncProblem> = emptySet()) {
    val retry get() = SyncProblem.NETWORK in problems || SyncProblem.RESPONSE in problems
    fun toJson() = JSONObject().put("at", at).put("checked", checked).put("found", found).put("posted", posted)
        .put("baselines", baselines).put("problems", JSONArray(problems.map { it.name }))
    companion object {
        fun fromJson(json: JSONObject) = MailSyncReport(json.getLong("at"), json.optInt("checked"), json.optInt("found"),
            json.optInt("posted"), json.optInt("baselines"), json.optJSONArray("problems")?.let { rows ->
                (0 until rows.length()).mapNotNull { name -> SyncProblem.entries.find { it.name == rows.optString(name) } }.toSet()
            } ?: emptySet())
    }
}

internal interface MailSyncAccess {
    fun enabled(): Boolean
    fun accounts(): List<MailAccount>
    fun state(account: MailAccount): NewMailState?
    fun load(account: MailAccount, previous: NewMailState?): Pair<NewMailState, List<MailSummary>>
    fun publish(account: MailAccount, message: MailSummary): Boolean
    fun save(account: MailAccount, state: NewMailState)
}

/** A refused notification must not consume the message's unseen state. */
internal class MailSyncRunner(private val access: MailSyncAccess, private val current: () -> Boolean = { true },
                              private val now: () -> Long = System::currentTimeMillis) {
    fun run(): MailSyncReport {
        var checked = 0; var found = 0; var posted = 0; var baselines = 0
        val problems = mutableSetOf<SyncProblem>()
        fun active() = current() && !Thread.currentThread().isInterrupted && access.enabled()
        try {
            if (active()) for (account in access.accounts().filter { it.hasWebSession }) {
                if (!active()) break
                try {
                    val previous = access.state(account)
                    val (next, messages) = access.load(account, previous)
                    if (!active()) break
                    if (access.accounts().none { it.id == account.id && it.webUid == account.webUid }) continue
                    checked++; found += messages.size
                    if (previous?.accountUid != account.webUid) baselines++
                    var delivered = true
                    for (message in messages) {
                        if (!active()) { delivered = false; break }
                        if (access.publish(account, message)) posted++
                        else { delivered = false; problems.add(SyncProblem.PERMISSION) }
                    }
                    if (delivered && active()) access.save(account, next)
                } catch (_: WebSessionRequiredException) { problems.add(SyncProblem.SESSION) }
                  catch (_: IOException) { problems.add(SyncProblem.NETWORK) }
                  catch (_: GeneralSecurityException) { problems.add(SyncProblem.STORAGE) }
                  catch (_: org.json.JSONException) { problems.add(SyncProblem.RESPONSE) }
                  catch (_: IllegalArgumentException) { problems.add(SyncProblem.RESPONSE) }
            }
        } catch (_: GeneralSecurityException) { problems.add(SyncProblem.STORAGE) }
        return MailSyncReport(now(), checked, found, posted, baselines, problems)
    }
}

internal object MailSync {
    private val lock = Any()
    fun check(context: Context, current: () -> Boolean = { true }): MailSyncReport = synchronized(lock) {
        val storage = MailStorage(context)
        val report = MailSyncRunner(object : MailSyncAccess {
            override fun enabled() = storage.notifications
            override fun accounts() = storage.accounts()
            override fun state(account: MailAccount) = storage.state(account.id)
            override fun load(account: MailAccount, previous: NewMailState?) = MailRepository.create(context, account).newMail(previous) { current() && storage.notifications }
            override fun publish(account: MailAccount, message: MailSummary) = MailSyncJob.notifyMessage(context, account, message)
            override fun save(account: MailAccount, state: NewMailState) = storage.setState(account.id, state)
        }, current).run()
        if (current() && !Thread.currentThread().isInterrupted) storage.lastSync = report
        report
    }
}
