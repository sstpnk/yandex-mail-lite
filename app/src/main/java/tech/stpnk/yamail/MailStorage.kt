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

    @Synchronized private fun write(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val encrypted = Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(preferences.edit().putString(name, encrypted).commit()) { "Не удалось сохранить данные на устройстве" }
    }

    @Synchronized fun accounts(): List<MailAccount> {
        val array = JSONArray(read("accounts") ?: "[]")
        return (0 until array.length()).map { array.getJSONObject(it).let { account ->
            MailAccount(account.getString("id"), account.getString("email"), account.getString("secret"), account.optBoolean("oauth"), account.optLong("expiresAt"))
        } }
    }

    @Synchronized fun saveAccount(account: MailAccount) {
        val list = accounts().filterNot { it.id == account.id || it.email.equals(account.email, true) } + account
        val array = JSONArray()
        list.forEach { array.put(accountJson(it)) }
        write("accounts", array.toString())
        activeId = account.id
    }

    @Synchronized fun removeAccount(id: String) {
        val remaining = accounts().filterNot { it.id == id }
        val array = JSONArray()
        remaining.forEach { array.put(accountJson(it)) }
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

    fun state(id: String): NewMailState? = read("$id:sync")?.let { JSONObject(it).let { obj ->
        NewMailState(obj.getLong("validity"), obj.getLong("uid"))
    } }
    fun setState(id: String, state: NewMailState) = write("$id:sync", JSONObject().put("validity", state.validity).put("uid", state.lastUid).toString())
    fun signature(id: String): String = read("$id:signature") ?: ""
    fun setSignature(id: String, text: String) = write("$id:signature", text)

    fun draft(id: String): ComposeDraft {
        val json = JSONObject(read("$id:draft") ?: "{}")
        return ComposeDraft(json.optString("to"), json.optString("cc"), json.optString("bcc"), json.optString("subject"),
            json.optString("body"), json.optString("replyId"), json.optBoolean("uncertain"), if (json.has("signature")) json.getString("signature") else null)
    }
    fun saveDraft(id: String, draft: ComposeDraft) = write("$id:draft", JSONObject().put("to", draft.to).put("cc", draft.cc)
        .put("bcc", draft.bcc).put("subject", draft.subject).put("body", draft.body).put("replyId", draft.replyId)
        .put("uncertain", draft.uncertain).apply { draft.signature?.let { put("signature", it) } }.toString())
    fun clearDraft(id: String) { preferences.edit().remove("$id:draft").apply() }

    fun oauthAttempt(): OAuthAttempt? = read("oauth-attempt")?.let { text ->
        val json = JSONObject(text)
        OAuthAttempt(json.getString("clientId"), json.getString("email"), json.getString("verifier"),
            json.getString("state"), json.getLong("createdAt"))
    }
    fun saveOAuthAttempt(attempt: OAuthAttempt) = write("oauth-attempt", JSONObject().put("clientId", attempt.clientId)
        .put("email", attempt.email).put("verifier", attempt.verifier).put("state", attempt.state)
        .put("createdAt", attempt.createdAt).toString())
    fun clearOAuthAttempt() { check(preferences.edit().remove("oauth-attempt").commit()) { "Не удалось завершить локальный вход" } }

    fun cache(id: String, folder: String, page: MailPage) {
        val rows = JSONArray()
        page.messages.take(100).forEach { rows.put(JSONObject().put("uid", it.ref.uid).put("from", it.from).put("subject", it.subject)
            .put("date", it.date).put("unread", it.unread).put("important", it.important).put("attachment", it.attachment)) }
        write("$id:cache", JSONObject().put("folder", folder).put("validity", page.validity).put("rows", rows).toString())
    }
    fun cached(id: String, folder: String): MailPage? {
        val json = JSONObject(read("$id:cache") ?: return null)
        if (json.getString("folder") != folder) return null
        val validity = json.getLong("validity")
        val rows = json.getJSONArray("rows")
        return MailPage(validity, (0 until rows.length()).map { rows.getJSONObject(it).let { row ->
            MailSummary(MailRef(folder, validity, row.getLong("uid")), row.getString("from"), row.getString("subject"),
                row.getLong("date"), row.getBoolean("unread"), row.getBoolean("important"), row.getBoolean("attachment"))
        } }, false)
    }

    private fun accountJson(account: MailAccount) = JSONObject().put("id", account.id).put("email", account.email)
        .put("secret", account.secret).put("oauth", account.oauth).put("expiresAt", account.expiresAt)
}
