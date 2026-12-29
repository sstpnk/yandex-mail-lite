package tech.stpnk.yamail

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MailStorage(context: Context) {
    companion object { private val accountLock = Any() }
    private val preferences = context.getSharedPreferences("mail", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("mail-v1", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("mail-v1", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    @Synchronized private fun read(name: String): String? {
        val encrypted = preferences.getString(name, null) ?: return null
        val data = Base64.decode(encrypted, Base64.NO_WRAP)
        require(data.size >= 28) { "Повреждено локальное хранилище" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(data.copyOfRange(12, data.size)).toString(Charsets.UTF_8)
    }

    @Synchronized private fun write(name: String, value: String, activeAccountId: String? = null) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val encrypted = Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        val editor = preferences.edit().putString(name, encrypted)
        if (activeAccountId != null) editor.putString("active", activeAccountId)
        check(editor.commit()) { "Не удалось сохранить данные на устройстве" }
    }

    fun accounts(): List<MailAccount> = synchronized(accountLock) {
        val array = JSONArray(read("accounts") ?: "[]")
        (0 until array.length()).map { MailAccount.fromJson(array.getJSONObject(it)) }
    }

    fun saveAccount(account: MailAccount): MailAccount = synchronized(accountLock) {
        require(account.hasWebSession) { "Почтовая сессия не подтверждена" }
        val saved = accounts()
        val existing = saved.find { it.webUid == account.webUid } ?: saved.find { it.email.equals(account.email, true) }
        val connected = account.copy(id = existing?.id ?: account.id)
        val list = saved.filterNot { it.id == connected.id || it.webUid == connected.webUid || it.email.equals(connected.email, true) } + connected
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        write("accounts", array.toString(), connected.id)
        connected
    }

    fun removeAccount(id: String): Unit = synchronized(accountLock) {
        val remaining = accounts().filterNot { it.id == id }
        val array = JSONArray()
        remaining.forEach { array.put(it.toJson()) }
        write("accounts", array.toString())
        val editor = preferences.edit()
        preferences.all.keys.filter { it.startsWith("$id:") }.forEach { editor.remove(it) }
        check(editor.commit())
        if (activeId == id) activeId = remaining.firstOrNull()?.id
    }

    var activeId: String?
        get() = preferences.getString("active", null)
        set(value) { preferences.edit().putString("active", value).apply() }
    var notifications: Boolean
        get() = preferences.getBoolean("notifications", false)
        set(value) { preferences.edit().putBoolean("notifications", value).apply() }
    var externalImages: Boolean
        get() = preferences.getBoolean("externalImages", true)
        set(value) { preferences.edit().putBoolean("externalImages", value).apply() }
    internal var lastSync: MailSyncReport?
        get() = try { preferences.getString("lastMailSync", null)?.let { MailSyncReport.fromJson(JSONObject(it)) } }
            catch (_: org.json.JSONException) { null }
        set(value) { preferences.edit().putString("lastMailSync", value?.toJson()?.toString()).apply() }

    fun state(id: String): NewMailState? {
        val json = JSONObject(read("$id:sync") ?: return null)
        if (json.optInt("timeVersion") != 2) return null
        val ids = json.getJSONArray("knownIds")
        return NewMailState(json.getString("accountUid"), (0 until ids.length()).map { ids.getString(it) }, json.getLong("newestDate"))
    }
    fun setState(id: String, state: NewMailState) = write("$id:sync", JSONObject().put("timeVersion", 2).put("accountUid", state.accountUid)
        .put("knownIds", JSONArray(state.knownIds)).put("newestDate", state.newestDate).toString())
    fun signature(id: String): String = read("$id:signature") ?: ""
    fun setSignature(id: String, text: String) = write("$id:signature", text)

    fun draft(id: String): ComposeDraft {
        val json = JSONObject(read("$id:draft") ?: "{}")
        val draft = ComposeDraft.fromJson(json)
        if (draft.hasContent) return draft
        clearDraft(id)
        return ComposeDraft()
    }
    fun saveDraft(id: String, draft: ComposeDraft) {
        if (draft.hasContent) write("$id:draft", draft.toJson().toString()) else clearDraft(id)
    }
    fun clearDraft(id: String) { preferences.edit().remove("$id:draft").apply() }

    fun refreshCookies(id: String, uid: String, cookies: String): Unit = synchronized(accountLock) {
        val accounts = accounts()
        if (accounts.none { it.id == id && it.webUid == uid && it.hasWebSession }) return
        write("accounts", JSONArray().apply {
            accounts.forEach { put(if (it.id == id && it.webUid == uid) it.copy(cookies = cookies).toJson() else it.toJson()) }
        }.toString())
    }

    fun cache(account: MailAccount, folder: String, page: MailPage): Unit = synchronized(accountLock) {
        if (accounts().none { it.id == account.id && it.webUid == account.webUid }) return
        val id = account.id
        val rows = JSONArray()
        page.messages.take(100).forEach { rows.put(JSONObject().put("mid", it.ref.mid).put("tid", it.ref.threadId).put("fid", it.ref.folder).put("from", it.from).put("subject", it.subject)
            .put("date", it.date).put("unread", it.unread).put("important", it.important).put("attachment", it.attachment)
            .put("snippet", it.snippet).put("count", it.count).put("senderEmail", it.senderEmail).put("avatarUrl", it.avatarUrl)
            .put("avatarText", it.avatarText).put("avatarColor", it.avatarColor).put("thumbnailUrl", it.thumbnailUrl).put("attachmentName", it.attachmentName)) }
        write("$id:cache", JSONObject().put("webVersion", 3).put("folder", folder).put("rows", rows).toString())
        if (folder == "INBOX" && state(id)?.accountUid != account.webUid) {
            setState(id, MailRules.nextState(account.webUid, page.messages, null))
        }
    }
    fun cached(id: String, folder: String): MailPage? {
        try {
            val json = JSONObject(read("$id:cache") ?: return null)
            if (json.optInt("webVersion") != 3 || json.getString("folder") != folder) return null
            val rows = json.getJSONArray("rows")
            return MailPage((0 until rows.length()).map { rows.getJSONObject(it).let { row ->
                MailSummary(MailRef(row.getString("fid"), row.getString("mid"), threadId = row.optString("tid")), row.getString("from"), row.getString("subject"),
                    row.getLong("date"), row.getBoolean("unread"), row.getBoolean("important"), row.getBoolean("attachment"), row.optString("snippet"), row.optInt("count", 1),
                    row.optString("senderEmail"), row.optString("avatarUrl"), row.optString("avatarText"), row.optString("avatarColor"), row.optString("thumbnailUrl"), row.optString("attachmentName"))
            } }, false)
        } catch (_: java.security.GeneralSecurityException) {
            // A damaged optional cache must not invalidate a verified account.
        } catch (_: org.json.JSONException) {
        } catch (_: IllegalArgumentException) {
        }
        preferences.edit().remove("$id:cache").apply()
        return null
    }
}
