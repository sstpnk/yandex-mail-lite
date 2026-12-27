package tech.stpnk.yamail

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class AppRelease(val version: String, val apkUrl: String)
class ReleaseUpdateException(message: String) : IOException(message)

object ReleaseUpdates {
    const val API_URL = "https://api.github.com/repos/sstpnk/yandex-mail-lite/releases/latest"
    private const val DOWNLOAD_PATH = "/sstpnk/yandex-mail-lite/releases/download/"

    private fun versionParts(version: String): List<Long> {
        val normalized = version.removePrefix("v")
        if (!normalized.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) throw ReleaseUpdateException("Не удалось определить версию релиза")
        return normalized.split('.').map { it.toLongOrNull() ?: throw ReleaseUpdateException("Не удалось определить версию релиза") }
    }
    fun newer(available: String, installed: String): Boolean {
        val candidate = versionParts(available); val current = versionParts(installed)
        for (i in candidate.indices) if (candidate[i] != current[i]) return candidate[i] > current[i]
        return false
    }
    fun parse(json: JSONObject): AppRelease {
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) throw ReleaseUpdateException("Стабильный релиз пока не опубликован")
        val tag = json.getString("tag_name")
        versionParts(tag)
        val assets = json.getJSONArray("assets")
        val candidates = (0 until assets.length()).map { assets.getJSONObject(it) }.filter {
            it.optString("name").endsWith(".apk", true) && it.optString("state") == "uploaded" && it.optLong("size") > 0
        }
        if (candidates.size != 1) throw ReleaseUpdateException("В релизе не найден однозначный APK для обновления")
        val source = candidates.single().getString("browser_download_url")
        val uri = try { URI(source) } catch (_: java.net.URISyntaxException) { throw ReleaseUpdateException("Некорректная ссылка на APK") }
        if (uri.scheme != "https" || uri.host != "github.com" || uri.port !in listOf(-1, 443) || uri.userInfo != null ||
            uri.query != null || uri.fragment != null || !uri.path.startsWith("$DOWNLOAD_PATH$tag/") ||
            !uri.path.endsWith(".apk", true) || uri.path.split('/').any { it in listOf(".", "..") })
            throw ReleaseUpdateException("Некорректная ссылка на APK")
        return AppRelease(tag.removePrefix("v"), source)
    }
    fun latest(): AppRelease? {
        val connection = URL(API_URL).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false; connection.connectTimeout = 10000; connection.readTimeout = 15000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "YaMail/${BuildConfig.VERSION_NAME}")
            when (connection.responseCode) {
                404 -> return null
                403, 429 -> throw ReleaseUpdateException("GitHub временно ограничил запросы. Повторите проверку позже.")
                200 -> Unit
                else -> throw ReleaseUpdateException("GitHub временно недоступен. Повторите проверку позже.")
            }
            val data = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(); val bytes = ByteArray(8192)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    if (output.size() + count > 512 * 1024) throw ReleaseUpdateException("Не удалось прочитать сведения о релизе")
                    output.write(bytes, 0, count)
                }
                output.toString("UTF-8")
            }
            return parse(JSONObject(data))
        } finally { connection.disconnect() }
    }
}
