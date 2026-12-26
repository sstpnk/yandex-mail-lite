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
    }
    override fun availableAccounts() = accounts
    override fun repository(selected: MailAccount): MailRepository {
        val profile = WebProfile(JSONObject().put("modelsPath", "/test").put("service", "WEB").put("version", "1")
            .put("actions", JSONObject().put("read", "read").put("unread", "unread"))
            .put("models", JSONObject().apply { listOf("folders", "messages", "change").forEach { put(it, it) } }))
        val transport = object : MailTransport {
            override val cookies = "synthetic=value"
            override fun post(path: String, json: JSONObject): JSONObject {
                val request = json.getJSONArray("models").getJSONObject(0); val name = request.getString("name"); val params = request.getJSONObject("params")
                requests.add(Triple(selected.id, name, params))
                val data = when (name) {
                    "folders" -> JSONObject().put("folders", JSONArray().put(JSONObject().put("fid", "in").put("symbol", "inbox").put("name", "Inbox")))
                    "messages" -> {
                        val first = params.getInt("first"); val query = params.optString("request")
                        val total = if (empty) 0 else if (query.isBlank()) 60 else if (query == "date-begin:2026-12-25 date-end:2026-12-25") 1 else 0
                        JSONObject().put("messages", JSONArray().apply {
                            for (i in first until minOf(first + 30, total)) put(JSONObject().put("fid", "in").put("mid", "m-$i").put("new", 1)
                                .put("subject", "Subject $i").put("firstline", "Synthetic message")
                                .put("date", JSONObject().put("timestamp", 1798192800000L - i * 1000L - if (selected.id == "b") 500 else 0))
                                .put("field", JSONArray().put(JSONObject().put("type", "from").put("name", "Sender").put("email", "sender@example.invalid"))))
                        }).put("details", JSONObject().put("has-more-pages", first + 30 < total))
                    }
                    else -> JSONObject().put("result", "ok")
                }
                return JSONObject().put("uid", selected.webUid).put("models", JSONArray().put(JSONObject().put("name", name).put("status", "ok").put("data", data)))
            }
            override fun form(path: String, fields: Map<String, String>) = JSONObject()
            override fun download(path: String) = byteArrayOf()
        }
        return MailRepository(selected, profile, transport)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w393dp-h760dp-xxhdpi")
class MailInteractionTest {
    private lateinit var controller: ActivityController<InteractionActivity>
    private lateinit var activity: InteractionActivity
    @Before fun start() {
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        InteractionActivity.accounts = listOf(MailAccount("a", "a@example.invalid", "synthetic=value", "1", "key", "in"))
        InteractionActivity.requests.clear(); InteractionActivity.empty = false
        controller = Robolectric.buildActivity(InteractionActivity::class.java).setup(); activity = controller.get()
        await { rows().size == 30 }
    }
    @After fun stop() { controller.pause().stop().destroy() }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun views() = descendants(activity.findViewById(android.R.id.content))
    private fun rows() = views().filter { it.tag is MailRef }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!condition() && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
        assertTrue("Expected UI state", condition())
    }
    private fun icon(name: String) = views().filterIsInstance<ImageButton>().first { it.contentDescription == name }
    @Test fun longPressStartsSelectionAndTapsAddThenBackClearsIt() {
        rows()[0].performLongClick(); rows()[1].performClick()
        assertEquals(2, views().count { it.contentDescription == "Выбрано" })
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "2" })
        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse(views().any { it.contentDescription == "Выбрано" })
        assertTrue(views().filterIsInstance<TextView>().any { it.text == "Входящие" })
    }
    @Test fun selectedReadUsesBulkRequest() {
        rows()[0].performLongClick(); rows()[1].performClick(); icon("Прочитано").performClick()
        await { InteractionActivity.requests.any { it.second == "change" } && views().none { it.contentDescription == "Выбрано" } }
        val request = InteractionActivity.requests.single { it.second == "change" }
        assertEquals("a", request.first); assertEquals(2, request.third.getJSONArray("mids").length())
    }
    @Test fun calendarFindsKnownDateWithInclusiveRange() {
        icon("Поиск по дате").performClick()
        val dialog = ShadowDialog.getLatestDialog() as DatePickerDialog
        dialog.updateDate(2026, 11, 25); dialog.getButton(DatePickerDialog.BUTTON_POSITIVE).performClick()
        await { rows().size == 1 }
        assertEquals("date-begin:2026-12-25 date-end:2026-12-25", InteractionActivity.requests.last { it.second == "messages" }.third.getString("request"))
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
