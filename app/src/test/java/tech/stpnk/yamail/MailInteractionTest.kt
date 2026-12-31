package tech.stpnk.yamail

import android.app.DatePickerDialog
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class InteractionActivity : MainActivity() {
    companion object {
        var accounts = listOf(MailAccount("a", "a@example.invalid", "synthetic=value", "1", "key", "in"))
        val requests = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        var empty = false
        var threaded = false
        val translationCalls = CopyOnWriteArrayList<Triple<MailBody, String, String>>()
        var translationFailure = false
        var languageFailure = false
        var syncSchedules = 0
        val localDrafts = java.util.concurrent.ConcurrentHashMap<String, ComposeDraft>()
        val savedForms = CopyOnWriteArrayList<Map<String, String>>()
        var failDraftSave = false
        var rejectDelete = false
        var translationGate: java.util.concurrent.CountDownLatch? = null
    }
    override fun availableAccounts() = accounts
    override fun scheduleMailSync() { syncSchedules++ }
    override fun loadLocalDraft(id: String) = localDrafts[id] ?: ComposeDraft()
    override fun storeLocalDraft(id: String, draft: ComposeDraft) {
        if (draft.hasContent) localDrafts[id] = draft else localDrafts.remove(id)
    }
    override fun removeLocalDraft(id: String) { localDrafts.remove(id) }
    override fun translationLanguages(): List<TranslationLanguage> {
        if (languageFailure) throw MailTranslationException("Catalog unavailable")
        return listOf(TranslationLanguage("en", "Английский"), TranslationLanguage("ru", "Русский"))
    }
    override fun translateLetter(body: MailBody, source: String, target: String): MailTranslation {
        translationCalls.add(Triple(body, source, target)); translationGate?.await(5, TimeUnit.SECONDS)
        if (translationFailure) throw MailTranslationException("Перевод недоступен. Повторите попытку.")
        return MailTranslation(body.copy(summary = body.summary.copy(subject = "Переведённая тема"), html = "<p>Переведённый текст</p>", text = "Переведённый текст"), "en", target)
    }
    override fun repository(selected: MailAccount): MailRepository {
        val profile = WebProfile(JSONObject().put("modelsPath", "/test").put("service", "WEB").put("version", "1")
            .put("composeModelsPath", "/compose").put("composeService", "COMPOSER").put("composeVersion", "1").put("savePath", "/save")
            .put("actions", JSONObject().put("read", "read").put("unread", "unread").put("move", "move").put("delete", "delete").put("spam", "spam"))
            .put("pinnedSymbol", "pin").put("clearMethod", "purge")
            .put("models", JSONObject().apply { listOf("folders", "messages", "change", "identity", "initCompose", "message", "body", "labels", "label", "unlabel", "folderClear", "translationLanguages").forEach { put(it, it) } }))
        val transport = object : MailTransport {
            override val cookies = "synthetic=value"
            override fun post(path: String, json: JSONObject): JSONObject {
                val responseModels = JSONArray()
                for (request in json.getJSONArray("models").objects()) {
                    val name = request.getString("name"); val params = request.getJSONObject("params")
                    requests.add(Triple(selected.id, name, params))
                    val data = when (name) {
                        "identity" -> JSONObject().put("uid", selected.webUid).put("ckey", "fresh-key")
                        "initCompose" -> JSONObject().put("messageId", "new-draft-id")
                        "translationLanguages" -> JSONObject().put("translationLangs", JSONArray().put(JSONObject().put("lang", "ru").put("name", "Русский"))
                            .put(JSONObject().put("lang", "en").put("name", "Английский")))
                        "message" -> JSONObject().put("mid", params.getString("mid")).put("fid", "in").put("new", 1).put("subject", "Reader subject")
                        "body" -> JSONObject().put("body", JSONArray().put(JSONObject().put("subtype", "html").put("content", "<p>Text</p><img src='https://images.example.invalid/photo.png'>")))
                        "folders" -> JSONObject().put("folders", JSONArray().put(JSONObject().put("fid", "in").put("symbol", "inbox").put("name", "Inbox"))
                            .put(JSONObject().put("fid", "trash").put("symbol", "trash").put("name", "Trash")))
                        "labels" -> JSONObject().put("labels", JSONArray().put(JSONObject().put("lid", "pinned-id").put("symbolicName", "pin")))
                        "messages" -> {
                            val first = params.getInt("first"); val query = params.optString("request")
                            val total = if (empty) 0 else if (params.has("tid")) 2 else if (query.isBlank()) 60 else if (query == "date-begin:2026-12-25 date-end:2026-12-25") 1 else 0
                            JSONObject().put("messages", JSONArray().apply {
                                for (i in first until minOf(first + 30, total)) put(JSONObject().put("fid", "in").put("mid", if (threaded && i == 0 && !params.has("tid")) "t900" else "m-$i").put("new", 1)
                                    .put("count", if (threaded && i == 0 && !params.has("tid")) 2 else 1).put("last_mid", "m-$i")
                                    .put("subject", "Subject $i").put("firstline", "Synthetic message")
                                    .put("date", JSONObject().put("timestamp", 1798192800000L - i * 1000L - if (selected.id == "b") 500 else 0))
                                    .put("field", JSONArray().put(JSONObject().put("type", "from").put("name", "Sender").put("email", "sender@example.invalid"))))
                            }).put("details", JSONObject().put("has-more-pages", first + 30 < total))
                        }
                        else -> JSONObject().put("result", "ok")
                    }
                    val refused = name == "change" && (json.optString("_ckey") != "fresh-key" || (params.optString("action") == "delete" && rejectDelete))
                    responseModels.put(JSONObject().put("name", name).put("status", if (refused) "error" else "ok").put("data", data))
                }
                return JSONObject().put("uid", selected.webUid).put("models", responseModels)
            }
            override fun form(path: String, fields: Map<String, String>): JSONObject {
                savedForms.add(fields.toMap())
                return JSONObject().put("status", if (failDraftSave) "error" else "ok").put("storedmid", "server-draft")
                    .put("\$sendbernar", JSONObject().put("status", "ok"))
            }
            override fun download(path: String) = byteArrayOf()
        }
        return MailRepository(selected, profile, transport)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w393dp-h760dp-xxhdpi", shadows = [ScaleAwareWebViewShadow::class])
class MailInteractionTest {
    private lateinit var controller: ActivityController<InteractionActivity>
    private lateinit var activity: InteractionActivity
    @Before fun start() {
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        InteractionActivity.accounts = listOf(MailAccount("a", "a@example.invalid", "synthetic=value", "1", "key", "in"))
        InteractionActivity.requests.clear(); InteractionActivity.empty = false; InteractionActivity.threaded = false
        InteractionActivity.translationCalls.clear(); InteractionActivity.translationFailure = false; InteractionActivity.languageFailure = false; InteractionActivity.translationGate = null
        InteractionActivity.syncSchedules = 0
        InteractionActivity.localDrafts.clear(); InteractionActivity.savedForms.clear(); InteractionActivity.failDraftSave = false
        InteractionActivity.rejectDelete = false
        controller = Robolectric.buildActivity(InteractionActivity::class.java).setup(); activity = controller.get()
        await { rows().size == 30 }
    }
    @After fun stop() { InteractionActivity.translationGate?.countDown(); controller.pause().stop().destroy() }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun views() = descendants(activity.findViewById(android.R.id.content)) + ShadowDialog.getShownDialogs()
        .filter { it.isShowing }.flatMap { descendants(it.window!!.decorView) }
    private fun rows() = views().filter { it.tag is MailRef }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!condition() && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
        assertTrue("Expected UI state", condition())
    }
    private fun icon(name: String) = views().filterIsInstance<ImageButton>().first { it.contentDescription == name }
    private fun textAction(name: String) = views().filterIsInstance<TextView>().first { it.text == name }
    private fun openTranslationOptions() {
        rows().first().performClick(); await { views().filterIsInstance<android.webkit.WebView>().isNotEmpty() }
        icon("Перевести письмо").performClick(); await { views().any { it.contentDescription == "Язык перевода" } }
    }
    private fun input(name: String) = views().filterIsInstance<android.widget.EditText>().first { it.contentDescription == name }
    @Test fun emptyOrWhitespaceOnlyEditorClosesWithoutDialogOrDraft() {
        for (value in listOf("", " \t\n\u00a0")) {
            icon("Написать").performClick(); input("Текст письма").setText(value)
            input("Подпись").setText("Automatic signature")
            controller.pause().resume()
            icon("Закрыть письмо").performClick()
            assertFalse(ShadowDialog.getShownDialogs().any { it.isShowing })
            assertTrue(views().any { it.contentDescription == "Написать" })
            assertTrue(InteractionActivity.localDrafts.isEmpty()); assertTrue(InteractionActivity.savedForms.isEmpty())
        }
    }
    @Test fun localDraftResumesFromComposeButtonAfterActivityRecreation() {
        icon("Написать").performClick(); input("Кому").setText("to@example.invalid")
        input("Тема").setText("Keep subject"); input("Текст письма").setText("Keep body")
        icon("Закрыть письмо").performClick()
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick()
        await { views().any { it.contentDescription == "Написать" } }
        controller.recreate(); activity = controller.get(); await { rows().isNotEmpty() }
        icon("Написать").performClick()
        assertEquals("to@example.invalid", input("Кому").text.toString())
        assertEquals("Keep subject", input("Тема").text.toString()); assertEquals("Keep body", input("Текст письма").text.toString())
        assertTrue(InteractionActivity.savedForms.isEmpty())
    }
    @Test fun serverDraftIsSavedInDraftsAndDoesNotReplaceTheNextNewLetter() {
        icon("Написать").performClick(); input("Текст письма").setText("Server draft text")
        icon("Закрыть письмо").performClick()
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        await { views().any { it.contentDescription == "Написать" } }
        assertEquals("yes", InteractionActivity.savedForms.single()["nosend"])
        assertEquals("draft", InteractionActivity.savedForms.single()["save_symbol"])
        assertTrue(InteractionActivity.localDrafts.isEmpty())
        icon("Написать").performClick(); assertEquals("", input("Текст письма").text.toString())
    }
    @Test fun rejectedServerSaveKeepsTheLocalDraftAndEditor() {
        InteractionActivity.failDraftSave = true
        icon("Написать").performClick(); input("Текст письма").setText("Do not lose this")
        icon("Закрыть письмо").performClick()
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        await { views().filterIsInstance<TextView>().any { it.text.toString().startsWith("Сохранение на сервере не подтверждено") } }
        assertEquals("Do not lose this", InteractionActivity.localDrafts["a"]!!.body)
        assertEquals("Do not lose this", input("Текст письма").text.toString())
    }
    @Test fun translationStartsOnlyOnClickAndOriginalCanBeShownWithoutNetwork() {
        openTranslationOptions()
        assertTrue(InteractionActivity.translationCalls.isEmpty())
        textAction("Перевести").performClick(); await { views().filterIsInstance<TextView>().any { it.text == "Переведённая тема" } }
        assertEquals("auto", InteractionActivity.translationCalls.single().second)
        assertEquals("ru", InteractionActivity.translationCalls.single().third)
        assertFalse(views().filterIsInstance<android.webkit.WebView>().single().settings.javaScriptEnabled)
        assertFalse(views().filterIsInstance<android.webkit.WebView>().single().settings.blockNetworkLoads)
        icon("Перевести письмо").performClick(); textAction("Показать оригинал").performClick(); assertTrue(views().filterIsInstance<TextView>().any { it.text == "Reader subject" })
        icon("Перевести письмо").performClick(); textAction("Показать перевод").performClick(); assertTrue(views().filterIsInstance<TextView>().any { it.text == "Переведённая тема" })
        assertEquals(1, InteractionActivity.translationCalls.size)
    }
    @Test fun completedTranslationShowsDetectedDirectionWithoutRepeatingTheRequest() {
        rows().first().performClick(); await { views().filterIsInstance<android.webkit.WebView>().isNotEmpty() }
        icon("Перевести письмо").performClick(); await { views().any { it.contentDescription == "Язык перевода" } }
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "Язык оригинала" })
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "→" })
        textAction("Перевести").performClick(); await { views().filterIsInstance<TextView>().any { it.text == "Переведённая тема" } }
        assertFalse(views().filterIsInstance<android.webkit.WebView>().single().settings.blockNetworkLoads)
        icon("Перевести письмо").performClick()
        assertTrue(views().any { it.contentDescription == "Направление перевода: Английский → Русский" })
        assertFalse(views().filterIsInstance<android.widget.Button>().any { it.text == "Перевести" || it.contentDescription == "Язык перевода" })
        textAction("Показать оригинал").performClick()
        icon("Перевести письмо").performClick(); textAction("Показать перевод").performClick()
        assertEquals(1, InteractionActivity.translationCalls.size)
        assertFalse(views().filterIsInstance<android.webkit.WebView>().single().settings.blockNetworkLoads)
    }
    @Test fun translationFailureKeepsTheOriginalAndAllowsRetry() {
        openTranslationOptions(); InteractionActivity.translationFailure = true
        textAction("Перевести").performClick(); await { views().filterIsInstance<TextView>().any { it.text == "Перевод недоступен. Повторите попытку." } }
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "Reader subject" }); assertTrue(textAction("Перевести").isEnabled)
        InteractionActivity.translationFailure = false; textAction("Перевести").performClick()
        await { views().filterIsInstance<TextView>().any { it.text == "Переведённая тема" } }
    }
    @Test fun staleTranslationCannotReplaceTheInboxAfterLeavingTheReader() {
        openTranslationOptions(); InteractionActivity.translationGate = java.util.concurrent.CountDownLatch(1)
        textAction("Перевести").performClick(); await { InteractionActivity.translationCalls.isNotEmpty() }
        activity.onBackPressedDispatcher.onBackPressed()
        InteractionActivity.translationGate!!.countDown(); await { rows().size == 30 }
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "Входящие" })
        assertFalse(views().filterIsInstance<TextView>().any { it.text == "Переведённая тема" })
    }
    @Test fun languageCatalogFailureDoesNotRequireMailLoginOrPreventTranslation() {
        InteractionActivity.languageFailure = true
        openTranslationOptions()
        assertTrue(views().filterIsInstance<TextView>().any { it.text.contains("Полный список языков недоступен") })
        assertFalse(InteractionActivity.requests.any { it.second == "translationLanguages" })
        textAction("Перевести").performClick()
        await { views().filterIsInstance<TextView>().any { it.text == "Переведённая тема" } }
    }
    @Test fun readerActionsFloatInOneRowWithEnoughSpaceBelowScrollableContent() {
        rows().first().performClick(); await { views().filterIsInstance<MailBodyWebView>().isNotEmpty() }
        val root = activity.findViewById<View>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(1179, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2280, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1179, 2280)
        val actions = views().first { it.contentDescription == "Действия с письмом" } as android.widget.LinearLayout
        assertEquals(android.widget.LinearLayout.HORIZONTAL, actions.orientation)
        assertEquals(3, actions.childCount)
        assertEquals(listOf("Ответить", "Ответить всем", "Переслать"), descendants(actions).filterIsInstance<ImageButton>().map { it.contentDescription.toString() })
        assertTrue(descendants(actions).filterIsInstance<ImageButton>().all { it.alpha < 1f && it.width >= 144 && it.height >= 144 })
        val scroll = views().first { it.contentDescription == "Содержимое письма" } as android.widget.ScrollView
        assertSame(scroll.parent, actions.parent)
        val margin = (actions.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin
        assertTrue(scroll.getChildAt(0).paddingBottom >= actions.height + margin + 48)
        assertEquals(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, views().filterIsInstance<MailBodyWebView>().single().layoutParams.height)
        assertTrue(views().filterIsInstance<TextView>().none { it.text in listOf("Ответить", "Ответить всем", "Переслать") })
        assertTrue(views().filterIsInstance<TextView>().none { it.text in listOf("Перевести", "Загрузить изображения", "Внешние изображения отключены") })
        assertSame(icon("Перевести письмо").parent, icon("Отключить внешние изображения").parent)
        assertTrue(views().filterIsInstance<android.webkit.WebView>().single().settings.useWideViewPort)
        assertTrue(views().filterIsInstance<android.webkit.WebView>().single().settings.loadWithOverviewMode)
    }
    @Test fun longPressStartsSelectionAndTapsAddThenBackClearsIt() {
        rows()[0].performLongClick(); rows()[1].performClick()
        assertEquals(2, views().count { it.contentDescription == "Выбрано" })
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "2" })
        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse(views().any { it.contentDescription == "Выбрано" })
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "Входящие" })
    }
    @Test fun backgroundSchedulingIsRestoredWhenReturningToAnExistingAccount() {
        assertTrue(InteractionActivity.syncSchedules > 0)
        val before = InteractionActivity.syncSchedules
        controller.pause().resume()
        assertTrue(InteractionActivity.syncSchedules > before)
    }
    @Test fun settingsButtonsHaveSidePaddingAndVerticalGaps() {
        icon("Открыть меню").performClick()
        (views().filterIsInstance<TextView>().first { it.text == "Настройки" }.parent as View).performClick()
        val buttons = views().filterIsInstance<android.widget.Button>().filterNot { it is android.widget.CompoundButton }
        assertTrue(buttons.any { it.text == "Проверить почту сейчас" })
        assertTrue(buttons.all { val p = it.layoutParams as android.widget.LinearLayout.LayoutParams; p.topMargin > 0 && p.bottomMargin > 0 })
        assertTrue((buttons.first().parent as View).paddingLeft > 0)
    }
    @Test fun selectedReadUsesBulkRequest() {
        rows()[0].performLongClick(); rows()[1].performClick(); icon("Прочитано").performClick()
        await { InteractionActivity.requests.any { it.second == "change" } && views().none { it.contentDescription == "Выбрано" } }
        val request = InteractionActivity.requests.single { it.second == "change" }
        assertEquals("a", request.first); assertEquals(2, request.third.getJSONArray("mids").length())
    }
    @Test fun trashLoadsIndividualMessagesRatherThanEmptyThreadGroups() {
        icon("Открыть меню").performClick()
        (views().filterIsInstance<TextView>().first { it.text == "Удалённые" }.parent as View).performClick()
        await { InteractionActivity.requests.any { it.second == "messages" && it.third.optString("fid") == "trash" } }
        val params = InteractionActivity.requests.last { it.second == "messages" && it.third.optString("fid") == "trash" }.third
        assertFalse(params.has("threaded"))
    }
    @Test fun readerDeletionUsesTheDeleteCommandAndFreshKeyThenReturnsToInbox() {
        rows().first().performClick(); await { views().filterIsInstance<android.webkit.WebView>().isNotEmpty() }
        icon("Действия").performClick(); views().first { it.contentDescription == "Удалить" }.performClick()
        await { views().any { it.contentDescription == "Написать" } }
        val deletion = InteractionActivity.requests.single { it.second == "change" && it.third.optString("action") == "delete" }
        assertEquals("a", deletion.first); assertEquals("trash", deletion.third.getString("movefile"))
        assertEquals("m-0", deletion.third.getJSONArray("mids").getString(0))
        assertFalse(rows().any { (it.tag as MailRef).mid == "m-0" })
    }
    @Test fun serverRefusalKeepsTheReaderAndDoesNotRetryDeletion() {
        InteractionActivity.rejectDelete = true
        rows().first().performClick(); await { views().filterIsInstance<android.webkit.WebView>().isNotEmpty() }
        icon("Действия").performClick(); views().first { it.contentDescription == "Удалить" }.performClick()
        await { views().filterIsInstance<TextView>().any { it.text.toString().contains("Веб-почта отклонила изменение письма") } }
        assertTrue(views().filterIsInstance<android.webkit.WebView>().isNotEmpty())
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "Reader subject" })
        assertEquals(1, InteractionActivity.requests.count { it.second == "change" && it.third.optString("action") == "delete" })
    }
    @Test fun externalImagesDefaultOnAndTheirGlobalChoiceSurvivesReopeningAndRestart() {
        rows().first().performClick()
        await { views().any { it.contentDescription == "Отключить внешние изображения" } }
        val web = views().filterIsInstance<android.webkit.WebView>().single()
        assertFalse(web.settings.blockNetworkLoads)
        assertFalse(web.settings.javaScriptEnabled)
        assertFalse(web.settings.allowFileAccess)
        assertFalse(web.settings.allowContentAccess)
        assertTrue(views().any { it.contentDescription == "Отключить внешние изображения" })
        icon("Отключить внешние изображения").performClick(); assertTrue(web.settings.blockNetworkLoads)
        activity.onBackPressedDispatcher.onBackPressed()
        await { rows().isNotEmpty() }
        rows()[1].performClick()
        await { views().filterIsInstance<android.webkit.WebView>().isNotEmpty() }
        assertTrue(views().filterIsInstance<android.webkit.WebView>().single().settings.blockNetworkLoads)
        controller.recreate(); activity = controller.get(); await { rows().isNotEmpty() }
        rows().first().performClick(); await { views().filterIsInstance<android.webkit.WebView>().isNotEmpty() }
        assertTrue(views().filterIsInstance<android.webkit.WebView>().single().settings.blockNetworkLoads)
        icon("Загрузить изображения").performClick()
        assertTrue(MailStorage(activity).externalImages)
        assertFalse(views().filterIsInstance<android.webkit.WebView>().single().settings.blockNetworkLoads)
    }
    @Test fun automaticReadUpdatesTheReaderActionToUnread() {
        rows().first().performClick()
        await { InteractionActivity.requests.any { it.second == "change" } && views().filterIsInstance<android.webkit.WebView>().isNotEmpty() }
        // A recorded request precedes its completion callback. Wait for the worker,
        // then drain the callback before inspecting the menu's updated read action.
        val worker = MainActivity::class.java.getDeclaredField("worker").apply { isAccessible = true }
            .get(activity) as java.util.concurrent.ExecutorService
        worker.submit {}.get(8, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        icon("Действия").performClick()
        val menu = descendants(ShadowDialog.getLatestDialog().window!!.decorView)
        assertTrue(menu.filterIsInstance<TextView>().any { it.text == "Не прочитано" })
        assertFalse(menu.filterIsInstance<TextView>().any { it.text == "Прочитано" })
    }
    @Test fun openingAThreadShowsAllItsMessagesAndBackReturnsToTheThread() {
        InteractionActivity.threaded = true
        icon("Поиск по дате").performClick()
        val picker = ShadowDialog.getLatestDialog() as DatePickerDialog
        picker.updateDate(2026, 11, 25); picker.getButton(DatePickerDialog.BUTTON_POSITIVE).performClick()
        await { rows().size == 1 }
        rows().single().performClick()
        await { views().count { it.contentDescription == "Открыть письмо цепочки" } == 2 }
        assertEquals("900", InteractionActivity.requests.last { it.second == "messages" }.third.getString("tid"))
        views().first { it.contentDescription == "Открыть письмо цепочки" }.performClick()
        await { views().filterIsInstance<android.webkit.WebView>().isNotEmpty() }
        activity.onBackPressedDispatcher.onBackPressed()
        await { views().count { it.contentDescription == "Открыть письмо цепочки" } == 2 }
    }
    @Test fun purgeRequiresExplicitConfirmationAndCancelDoesNotSendIt() {
        icon("Открыть меню").performClick()
        fun clearEntry() = views().first { it.contentDescription == "Очистить «Удалённые»" }
        val broom = clearEntry()
        assertTrue(broom is ImageButton)
        assertTrue(descendants(broom.parent as View).filterIsInstance<TextView>().any { it.text == "Удалённые" })
        assertFalse(views().filterIsInstance<TextView>().any { it.text == "Очистить «Удалённые»" })
        clearEntry().performClick()
        val cancel = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        cancel.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertFalse(InteractionActivity.requests.any { it.second == "folderClear" })
        icon("Открыть меню").performClick()
        clearEntry().performClick()
        val confirm = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        confirm.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        await { InteractionActivity.requests.any { it.second == "folderClear" } }
        assertEquals("trash", InteractionActivity.requests.single { it.second == "folderClear" }.third.getString("fid"))
    }
    @Test fun pinnedFilterUsesTheServerLabel() {
        icon("Открыть меню").performClick()
        (views().filterIsInstance<TextView>().first { it.text == "Закреплённые" }.parent as View).performClick()
        await { InteractionActivity.requests.any { it.second == "messages" && it.third.optString("lid") == "pinned-id" } }
        val query = InteractionActivity.requests.last { it.second == "messages" }.third
        assertFalse(query.has("fid"))
    }
    @Test fun calendarFindsKnownDateWithInclusiveRange() {
        icon("Поиск по дате").performClick()
        val dialog = ShadowDialog.getLatestDialog() as DatePickerDialog
        dialog.updateDate(2026, 11, 25); dialog.getButton(DatePickerDialog.BUTTON_POSITIVE).performClick()
        await { rows().size == 1 }
        assertEquals("date-begin:2026-12-25 date-end:2026-12-25", InteractionActivity.requests.last { it.second == "messages" }.third.getString("request"))
        assertFalse(InteractionActivity.requests.last { it.second == "messages" }.third.has("threaded"))
    }
    @Test fun nearEndLoadsOneNextPageWithoutButtons() {
        val root = activity.findViewById<View>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(1179, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2280, View.MeasureSpec.EXACTLY)); root.layout(0, 0, 1179, 2280)
        val scroll = views().filterIsInstance<MailScrollView>().single()
        scroll.scrollTo(0, scroll.getChildAt(0).height); scroll.checkEnd(); scroll.checkEnd()
        await { rows().size == 60 }
        assertEquals(1, InteractionActivity.requests.count { it.second == "messages" && it.third.getInt("first") == 30 })
        assertFalse(views().filterIsInstance<TextView>().any { it.text in listOf("Загрузить ещё", "Обновить") })
    }
    @Test fun unifiedBulkActionKeepsIdenticalIdsInTheirOwnAccounts() {
        InteractionActivity.accounts = InteractionActivity.accounts + MailAccount("b", "b@example.invalid", "synthetic=value", "2", "key-b", "in")
        icon("Открыть меню").performClick()
        (views().filterIsInstance<TextView>().first { it.text == "Все входящие" }.parent as View).performClick()
        await { rows().map { (it.tag as MailRef).accountId }.toSet() == setOf("a", "b") }
        rows()[0].performLongClick(); rows()[1].performClick(); icon("Прочитано").performClick()
        await { InteractionActivity.requests.count { it.second == "change" } == 2 }
        assertEquals(setOf("a", "b"), InteractionActivity.requests.filter { it.second == "change" }.map { it.first }.toSet())
        assertTrue(InteractionActivity.requests.filter { it.second == "change" }.all { it.third.getJSONArray("mids").getString(0) == "m-0" })
    }
    @Test fun emptyFolderShowsTrayIllustration() {
        InteractionActivity.empty = true
        icon("Поиск по дате").performClick()
        val dialog = ShadowDialog.getLatestDialog() as DatePickerDialog
        dialog.getButton(DatePickerDialog.BUTTON_POSITIVE).performClick()
        await { views().filterIsInstance<android.widget.ImageView>().any { it.drawable is MailEmptyDrawable } }
        assertFalse(views().filterIsInstance<TextView>().any { it.text == "Здесь пока нет писем" })
    }
    @Test fun horizontalSwipeRevealsActionsWithoutOpeningMessage() {
        val root = activity.findViewById<View>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(1179, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2280, View.MeasureSpec.EXACTLY)); root.layout(0, 0, 1179, 2280)
        val row = views().filterIsInstance<MailSwipeRow>().first()
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 600f, 60f, 0)
        row.onInterceptTouchEvent(down); down.recycle()
        val move = MotionEvent.obtain(0, 30, MotionEvent.ACTION_MOVE, 220f, 62f, 0)
        assertTrue(row.onInterceptTouchEvent(move)); row.onTouchEvent(move); move.recycle()
        assertTrue(rows().first().translationX < -100)
        assertFalse(InteractionActivity.requests.any { it.second == "body" || it.second == "message" })
    }
    @Test fun fullRightSwipeMarksReadInTheOwningAccount() {
        val root = activity.findViewById<View>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(1179, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2280, View.MeasureSpec.EXACTLY)); root.layout(0, 0, 1179, 2280)
        val row = views().filterIsInstance<MailSwipeRow>().first()
        fun event(action: Int, x: Float) = MotionEvent.obtain(0, 50, action, x, 60f, 0)
        event(MotionEvent.ACTION_DOWN, 30f).also { row.onInterceptTouchEvent(it); it.recycle() }
        event(MotionEvent.ACTION_MOVE, 1100f).also { row.onInterceptTouchEvent(it); row.onTouchEvent(it); it.recycle() }
        event(MotionEvent.ACTION_UP, 1100f).also { row.onTouchEvent(it); it.recycle() }
        await { InteractionActivity.requests.any { it.second == "change" } }
        assertEquals("a", InteractionActivity.requests.single { it.second == "change" }.first)
    }
    @Test fun pullDownAtTopRefreshesWithoutAnExtraButton() {
        val before = InteractionActivity.requests.count { it.second == "messages" }
        val scroll = views().filterIsInstance<MailScrollView>().single()
        fun event(action: Int, y: Float) = MotionEvent.obtain(0, 50, action, 50f, y, 0)
        event(MotionEvent.ACTION_DOWN, 20f).also { scroll.onInterceptTouchEvent(it); it.recycle() }
        event(MotionEvent.ACTION_MOVE, 350f).also { assertTrue(scroll.onInterceptTouchEvent(it)); scroll.onTouchEvent(it); it.recycle() }
        event(MotionEvent.ACTION_UP, 350f).also { scroll.onTouchEvent(it); it.recycle() }
        await { InteractionActivity.requests.count { it.second == "messages" } > before }
    }
}
