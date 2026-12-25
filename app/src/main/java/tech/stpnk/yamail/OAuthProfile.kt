package tech.stpnk.yamail

import org.json.JSONObject
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

object OAuthProfile {
    fun account(token: String, expiresIn: Long): MailAccount {
        val connection = URL("https://login.yandex.ru/info?format=json").openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 15000; connection.readTimeout = 15000; connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "OAuth $token")
            check(connection.responseCode == 200) { "Яндекс ID не предоставил данные аккаунта" }
            val json = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val email = json.optString("default_email")
            check(email.contains('@')) { "В регистрации Яндекс ID требуется разрешение на адрес электронной почты" }
            return MailAccount(UUID.randomUUID().toString(), email, token, true,
                if (expiresIn > 0) System.currentTimeMillis() + expiresIn.coerceAtMost(315360000L) * 1000 else 0)
        } finally { connection.disconnect() }
    }
}
