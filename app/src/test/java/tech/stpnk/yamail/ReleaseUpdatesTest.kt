package tech.stpnk.yamail

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleaseUpdatesTest {
    private fun release(): JSONObject = JSONObject().put("tag_name", "v0.2.0").put("draft", false).put("prerelease", false)
        .put("assets", JSONArray().put(JSONObject().put("name", "Я.Почта-0.2.0.apk").put("state", "uploaded").put("size", 200000)
            .put("browser_download_url", "https://github.com/sstpnk/yandex-mail-lite/releases/download/v0.2.0/%D0%AF.%D0%9F%D0%BE%D1%87%D1%82%D0%B0-0.2.0.apk")))
    private fun rejects(json: JSONObject) {
        try { ReleaseUpdates.parse(json); fail("Expected release rejection") } catch (_: ReleaseUpdateException) { }
    }
    @Test fun versionsCompareNumericallyAndNeverDowngrade() {
        assertTrue(ReleaseUpdates.newer("0.10.0", "0.2.0"))
        assertTrue(ReleaseUpdates.newer("v1.0.0", "0.99.99"))
        assertTrue(ReleaseUpdates.newer("0.1.1", "0.1.0"))
        assertFalse(ReleaseUpdates.newer("v0.1.0", "0.1.0"))
        assertFalse(ReleaseUpdates.newer("0.1.0", "0.2.0"))
    }
    @Test fun stableReleaseAcceptsTheRussianApkName() {
        val parsed = ReleaseUpdates.parse(release())
        assertEquals("0.2.0", parsed.version)
        assertTrue(parsed.apkUrl.endsWith("0.2.0.apk"))
    }
    @Test fun checksumAssetsDoNotConfuseTheApkSelection() {
        val json = release()
        json.getJSONArray("assets").put(JSONObject().put("name", "SHA256SUMS.txt").put("state", "uploaded").put("size", 100))
        assertEquals("0.2.0", ReleaseUpdates.parse(json).version)
    }
    @Test fun draftsAndPrereleasesAreNotOffered() {
        rejects(release().put("draft", true)); rejects(release().put("prerelease", true))
    }
    @Test fun absentOrAmbiguousApksAreNotOffered() {
        rejects(release().put("assets", JSONArray()))
        val json = release(); json.getJSONArray("assets").put(json.getJSONArray("assets").getJSONObject(0))
        rejects(json)
        val empty = release(); empty.getJSONArray("assets").getJSONObject(0).put("size", 0); rejects(empty)
    }
    @Test fun foreignOriginsPathsCredentialsAndTagsAreRejected() {
        for (url in listOf("http://github.com/sstpnk/yandex-mail-lite/releases/download/v0.2.0/app.apk",
            "https://github.com.evil.invalid/sstpnk/yandex-mail-lite/releases/download/v0.2.0/app.apk",
            "https://person@github.com/sstpnk/yandex-mail-lite/releases/download/v0.2.0/app.apk",
            "https://github.com/sstpnk/other/releases/download/v0.2.0/app.apk",
            "https://github.com/sstpnk/yandex-mail-lite/releases/download/v0.1.0/app.apk",
            "https://github.com/sstpnk/yandex-mail-lite/releases/download/v0.2.0/%2e%2e/app.apk",
            "https://github.com/sstpnk/yandex-mail-lite/releases/download/v0.2.0/app.apk?redirect=elsewhere")) {
            val json = release(); json.getJSONArray("assets").getJSONObject(0).put("browser_download_url", url); rejects(json)
        }
    }
    @Test fun malformedAndOverflowingVersionsAreRejected() {
        rejects(release().put("tag_name", "v0.2.0-beta"))
        rejects(release().put("tag_name", "99999999999999999999999999.0.0"))
        rejects(release().put("tag_name", "latest"))
    }
}
