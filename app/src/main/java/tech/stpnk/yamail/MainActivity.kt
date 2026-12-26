package tech.stpnk.yamail

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.app.DatePickerDialog
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.text.TextUtils
import java.util.Calendar
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors

open class MainActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var storage: MailStorage
    private lateinit var frame: FrameLayout
    private lateinit var column: LinearLayout
    private lateinit var status: TextView
    private var account: MailAccount? = null
    private var folders = emptyList<MailFolder>()
    private var folder = "INBOX"
    private var query = ""
    private var filter = ""
    private var page = MailPage(emptyList(), false)
    private var generation = 0
    private var screen = "login"
    private var demo = false
    private var editor: (() -> ComposeDraft)? = null
    private var editorAccount: String? = null
    private var sending = false
    private var web: WebView? = null
    private var attachmentBytes: ByteArray? = null
    private var openingNotification = false
    private lateinit var images: MailImages
    private val expandedFolders = mutableSetOf<String>()
    private val profiles = mutableMapOf<String, MailSummary>()
    private val webLogin = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val id = result.data?.getStringExtra("accountId")
            try {
                val connected = id?.let { wanted -> availableAccounts().find { it.id == wanted } }
                if (connected?.hasWebSession == true) openAccount(connected)
                else login("Яндекс подтвердил вход, но сохранённый аккаунт не найден. Повторите подключение.")
            } catch (_: java.security.GeneralSecurityException) {
                login("Android не смог открыть сохранённую сессию. Повторите подключение.")
            }
        } else login("Вход не завершён: окно Яндекса закрылось до сохранения аккаунта. Повторите подключение.")
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        storage.notifications = granted; MailSyncJob.schedule(this); settings()
    }
    private val saveAttachment = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val bytes = attachmentBytes; attachmentBytes = null
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) {
            if (bytes == null) notice("Вложение не сохранено: экран был пересоздан. Откройте письмо и повторите скачивание.")
            else task({ contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Не удалось открыть выбранный файл") }, { Toast.makeText(this, "Вложение сохранено", Toast.LENGTH_SHORT).show() })
        }
    }
    private val background = Color.rgb(18, 18, 18)
    private val secondary = Color.rgb(145, 145, 149)
    private val drawerColor = Color.rgb(45, 55, 78)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        storage = MailStorage(this)
        images = MailImages(this, WebProfile.load(this))
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { goBack() }
        })
        try {
            val accounts = availableAccounts()
            account = accounts.find { it.id == storage.activeId } ?: accounts.firstOrNull()
            folder = state?.getString("folder") ?: "INBOX"
            if (account?.hasWebSession != true) login()
            else if (state?.getString("screen") == "compose") compose(storage.draft(account!!.id)) else inbox()
            if (account?.hasWebSession == true && intent.hasExtra("mid")) openNotification(intent)
        } catch (_: java.security.GeneralSecurityException) {
            login("Android не смог открыть защищённое хранилище. Данные не удалены.")
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); openNotification(intent) }
    override fun onResume() {
        super.onResume()
        if (screen != "login") return
        try {
            val saved = availableAccounts().filter { it.hasWebSession }
            val connected = saved.find { it.id == storage.activeId } ?: saved.firstOrNull()
            if (connected != null) openAccount(connected)
        } catch (_: java.security.GeneralSecurityException) {
            status.setText(R.string.saved_session_unavailable)
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        saveEditor(); outState.putString("screen", screen); outState.putString("folder", folder)
        super.onSaveInstanceState(outState)
    }
    override fun onPause() { saveEditor(); super.onPause() }
    override fun onDestroy() { web?.destroy(); images.close(); worker.shutdownNow(); super.onDestroy() }

    private fun saveEditor() {
        val id = editorAccount ?: return
        editor?.let { storage.saveDraft(id, it()) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun shape(color: Int, radius: Int = 0) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun text(value: CharSequence, size: Float = 14f, color: Int = Color.rgb(233, 233, 235), bold: Boolean = false) = TextView(this).apply {
        this.text = value; textSize = size; setTextColor(color); includeFontPadding = false
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }
    private fun label(value: String, size: Float = 14f, color: Int = Color.rgb(233, 233, 235), bold: Boolean = false) = text(value, size, color, bold).apply {
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }
    private fun statusLabel(value: String = "") = MailStatusView(this).apply {
        text = value; textSize = 12f; setTextColor(secondary); includeFontPadding = false
        setPadding(dp(12), dp(6), dp(12), dp(6))
    }
    private fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun button(title: String, action: () -> Unit) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = title; isAllCaps = false; textSize = 14f; minHeight = dp(40); setTextColor(Color.rgb(229, 229, 232))
        background = shape(Color.rgb(36, 36, 39), 8); setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { action() }
    }
    private fun actionIcon(title: String, icon: MailIcon, tint: Int = Color.rgb(235, 235, 237), action: () -> Unit) = ImageButton(this).apply {
        setImageDrawable(MailIconDrawable(icon, tint)); background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        contentDescription = title; setPadding(dp(13), dp(13), dp(13), dp(13)); isFocusable = true; setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }
    private fun field(hint: String, value: String = "", multiline: Boolean = false) = EditText(this).apply {
        this.hint = hint; contentDescription = hint; setText(value); textSize = 14f; setTextColor(Color.rgb(235, 235, 237)); setHintTextColor(secondary)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL); includeFontPadding = false; background = null; minimumHeight = 0
        setPadding(dp(12), dp(10), dp(12), dp(10)); isSingleLine = !multiline
        inputType = if (multiline) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES else InputType.TYPE_CLASS_TEXT
        isSaveEnabled = false
    }
    private fun fillScroll(content: View): ScrollView = ScrollView(this).apply {
        isFillViewport = true; addView(content); column.addView(this, LinearLayout.LayoutParams(-1, 0, 1f))
    }
    private fun base(name: String) {
        generation++
        editor = null; editorAccount = null
        web?.destroy(); web = null
        screen = name
        frame = FrameLayout(this).apply { setBackgroundColor(this@MainActivity.background) }
        column = vertical()
        frame.addView(column, FrameLayout.LayoutParams(-1, -1))
        frame.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(frame); frame.requestApplyInsets()
    }
    private fun toolbar(title: String, back: Boolean = false, actions: List<Triple<String, MailIcon, () -> Unit>> = emptyList()) {
        val bar = row().apply { setBackgroundColor(this@MainActivity.background) }
        bar.addView(actionIcon(if (back) "Назад" else "Открыть меню", if (back) MailIcon.BACK else MailIcon.MENU) { if (back) goBack() else drawer() })
        bar.addView(text(title, 18f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        actions.forEach { (name, icon, click) -> bar.addView(actionIcon(name, icon, action = click)) }
        column.addView(bar)
        column.addView(View(this).apply { setBackgroundColor(Color.rgb(48, 48, 50)) }, LinearLayout.LayoutParams(-1, dp(1)))
    }
    private fun notice(text: String) { AlertDialog.Builder(this).setMessage(text).setPositiveButton("Понятно", null).show() }
    private fun fail(error: Exception): String = when (error) {
        is WebSessionRequiredException -> "Сессия истекла. Откройте Аккаунты и войдите в Яндекс снова."
        is WebMailException -> error.message ?: "Веб-почта отклонила запрос"
        is javax.net.ssl.SSLException -> "Не удалось проверить защищённое соединение с сервером. Проверьте дату и сеть на телефоне."
        is IOException -> "Не удалось выполнить запрос к почте. Проверьте соединение и повторите."
        is org.json.JSONException, is ClassCastException -> "Не удалось прочитать данные почты. Повторите загрузку."
        is IllegalStateException, is IllegalArgumentException -> error.message ?: "Действие недоступно"
        else -> "Не удалось выполнить действие. Данные не удалены."
    }
    private fun <T> task(work: () -> T, done: (T) -> Unit, error: (Exception) -> Unit = { notice(fail(it)) }) {
        val current = generation
        worker.execute {
            try {
                val result = work()
                runOnUiThread { if (!isFinishing && !isDestroyed && generation == current) done(result) }
            } catch (exception: Exception) {
                runOnUiThread { if (!isFinishing && !isDestroyed && generation == current) error(exception) }
            }
        }
    }

    private fun login(message: String = "") {
        demo = false
        base("login")
        val content = vertical().apply { setPadding(dp(12), dp(24), dp(12), dp(24)) }
        content.addView(label("Я.Почта Lite", 28f, bold = true))
        content.addView(label("Ваша почта. Без рекламы и лишних сервисов.", color = secondary))
        content.addView(button("Войти в Яндекс Почту") { webLogin.launch(Intent(this, WebLoginActivity::class.java)) })
        content.addView(label("Выберите аккаунт на странице Яндекса. Приложение сохранит почтовую сессию на этом телефоне.", 14f, secondary))
        if (message.isNotBlank()) content.addView(label(message, color = Color.rgb(255, 170, 140)))
        status = statusLabel(); content.addView(status)
        content.addView(button("Посмотреть интерфейс без входа") { demo = true; folder = "INBOX"; inbox() })
        if (account?.hasWebSession == true) content.addView(button("Вернуться к аккаунту") { inbox() })
        fillScroll(content)
    }

    protected open fun availableAccounts(): List<MailAccount> = storage.accounts()
    protected open fun repository(selected: MailAccount): MailRepository = MailRepository.create(this, selected)

    private fun openAccount(connected: MailAccount) {
        account = connected; folders = emptyList(); page = MailPage(emptyList(), false)
        folder = "INBOX"; query = ""; filter = ""; demo = false
        inbox()
        try { MailSyncJob.schedule(this) }
        catch (_: IllegalStateException) { notice("Аккаунт подключён. Не удалось запланировать фоновую проверку почты; включите её в настройках позднее.") }
    }

    private fun inbox(load: Boolean = true) {
        base("inbox")
        val title = when (filter) { "unread" -> "Непрочитанные"; "important" -> "Важные"; "news" -> "Рассылки"; "social" -> "Социальные сети"; "attachments" -> "С вложениями"; else -> if (folder == "INBOX") "Входящие" else folders.find { it.name == folder }?.label ?: "Входящие" }
        toolbar(title, actions = listOf(Triple("Поиск по дате", MailIcon.CALENDAR) { dateSearch() }, Triple("Поиск", MailIcon.SEARCH) { search() }, Triple("Написать", MailIcon.COMPOSE) { if (demo) compose() else compose(storage.draft(account!!.id)) }))
        status = statusLabel(if (demo) "Предпросмотр · вымышленные письма" else "")
        column.addView(status)
        if (query.isNotBlank()) column.addView(button("Поиск: $query  ×") { query = ""; inbox() })
        if (demo) {
            val now = System.currentTimeMillis()
            page = MailPage(listOf(
                MailSummary(MailRef("INBOX", "demo-2"), "Алексей Иванов", "Встреча и материалы", now, true, true, true, "Отправляю материалы к нашей встрече.", 2, attachmentName = "Материалы.png"),
                MailSummary(MailRef("INBOX", "demo-1"), "Команда проекта", "Итоги недели", now - 86_400_000, false, false, false, "Отправляем материалы и планы на следующую неделю."),
                MailSummary(MailRef("INBOX", "demo-3"), "Служба уведомлений", "Вход в аккаунт", now - 40 * 86_400_000L, false, false, false, "Информация о недавнем входе и настройках безопасности.", avatarColor = "#E3413C"),
                MailSummary(MailRef("INBOX", "demo-4"), "Проект Север", "Материалы для встречи", now - 45 * 86_400_000L, false, false, false, "Собрали документы и ответы на ваши вопросы.", 4, avatarColor = "#16B784"),
                MailSummary(MailRef("INBOX", "demo-5"), "Рабочая группа", "План на следующий месяц", now - 70 * 86_400_000L, false, false, false, "Пожалуйста, посмотрите обновлённый план работы.")), false)
            renderMessages(); return
        }
        val selected = account ?: run { login(); return }
        if (load) {
            if (query.isBlank() && filter.isBlank()) storage.cached(selected.id, folder)?.let { page = it; renderMessages(); status.text = "Сохранённый список · обновление…" }
            val loading = label("Загрузка писем…", color = secondary)
            if (column.childCount < if (query.isBlank()) 4 else 5) column.addView(loading)
            val target = folder; val search = query; val currentFilter = filter
            task({
                val repository = repository(selected)
                val items = repository.folders()
                val result = repository.messages(target, query = search, unread = currentFilter == "unread", important = currentFilter == "important", category = currentFilter.takeIf { it == "news" || it == "social" }.orEmpty(), attachments = currentFilter == "attachments")
                items to result
            }, { (items, result) ->
                folders = items; page = result; inbox(false)
                if (search.isBlank() && currentFilter.isBlank()) task({ storage.cache(selected, target, result) }, {}, {
                    status.text = "Письма загружены. Не удалось сохранить локальную копию на устройстве."
                })
            }, { error ->
                column.removeView(loading)
                status.text = fail(error)
                if (error is WebSessionRequiredException) column.addView(button("Повторить вход") { login() })
                column.addView(button("Повторить") { inbox() })
            })
        } else renderMessages()
    }

    private fun avatar(message: MailSummary, size: Int = 40): FrameLayout {
        val color = if (message.avatarColor.matches(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?"))) Color.parseColor(message.avatarColor) else Color.rgb(66, 174, 218)
        return FrameLayout(this).apply {
            background = shape(color, size / 2); clipToOutline = true
            addView(text(message.avatarText.ifBlank { message.from.take(1).uppercase() }, size * 0.48f, Color.WHITE).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
            addView(ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; images.load(this, message.avatarUrl) }, FrameLayout.LayoutParams(-1, -1))
            contentDescription = "Отправитель: ${message.from}"
        }
    }

    private fun renderMessages() {
        while (column.childCount > (if (query.isBlank()) 3 else 4)) column.removeViewAt(column.childCount - 1)
        val list = vertical()
        var lastGroup = ""
        for (message in page.messages) {
            val group = MailPresentation.group(message.date)
            if (group != lastGroup) {
                list.addView(text(group, 13f, secondary, true).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0); setBackgroundColor(Color.rgb(33, 34, 36)) }, LinearLayout.LayoutParams(-1, dp(40)))
                lastGroup = group
            }
            val line = row().apply {
                gravity = Gravity.TOP; minimumHeight = dp(84); setPadding(dp(12), dp(12), dp(12), dp(12))
                if (message.important) setBackgroundColor(Color.rgb(53, 40, 37))
            }
            val left = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
            left.addView(avatar(message), LinearLayout.LayoutParams(dp(40), dp(40)))
            left.addView(View(this).apply {
                background = shape(if (message.unread) Color.rgb(16, 16, 16) else Color.TRANSPARENT, 5).apply { if (!message.unread) setStroke(dp(1), Color.rgb(41, 41, 43)) }
                contentDescription = if (message.unread) "Непрочитанное письмо" else "Прочитанное письмо"
            }, LinearLayout.LayoutParams(dp(9), dp(9)).apply { topMargin = dp(8) })
            line.addView(left, LinearLayout.LayoutParams(dp(40), -2).apply { rightMargin = dp(12) })
            val details = vertical()
            val heading = row().apply { gravity = Gravity.TOP }
            val sender: CharSequence = if (message.important) SpannableString("  ${message.from}").apply {
                val icon = MailIconDrawable(MailIcon.IMPORTANT, Color.rgb(246, 40, 55)).apply { setBounds(0, 0, dp(9), dp(12)) }
                setSpan(ImageSpan(icon, ImageSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else message.from
            heading.addView(text(sender, 14f, bold = message.unread).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, dp(21), 1f))
            heading.addView(text(MailPresentation.date(message.date), 12f, secondary).apply { gravity = Gravity.END; setPadding(dp(6), dp(1), 0, 0) }, LinearLayout.LayoutParams(-2, dp(21)))
            details.addView(heading)
            val subjectRow = row().apply { gravity = Gravity.TOP }
            subjectRow.addView(text(message.subject, 14f, bold = message.unread).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, dp(21), 1f))
            if (message.count > 1) subjectRow.addView(text(message.count.toString(), 11f, secondary).apply { gravity = Gravity.CENTER; background = shape(Color.rgb(39, 39, 43), 1) }, LinearLayout.LayoutParams(dp(15), dp(17)).apply { leftMargin = dp(6) })
            details.addView(subjectRow)
            if (message.snippet.isNotBlank()) details.addView(text(message.snippet, 13f, secondary).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(dp(2).toFloat(), 1f) })
            if (message.attachment) {
                if (message.thumbnailUrl.isNotBlank()) details.addView(ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP; background = shape(Color.rgb(42, 42, 44), 5); clipToOutline = true
                    contentDescription = "Превью: ${message.attachmentName}"; images.load(this, message.thumbnailUrl, account)
                }, LinearLayout.LayoutParams(dp(100), dp(70)).apply { topMargin = dp(9) })
                else details.addView(row().apply {
                    setPadding(dp(6), dp(5), dp(8), dp(5)); background = shape(Color.rgb(41, 41, 43), 4)
                    addView(ImageView(this@MainActivity).apply { setImageDrawable(MailIconDrawable(MailIcon.ATTACHMENT, secondary)) }, LinearLayout.LayoutParams(dp(14), dp(14)))
                    addView(text(message.attachmentName.ifBlank { "Вложение" }, 11f, secondary).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(5), 0, 0, 0) })
                }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(7) })
            }
            line.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            line.tag = message.ref
            line.setOnClickListener { openMessage(message.ref) }
            line.setOnLongClickListener { if (!demo) messageActions(message) else notice("Это вымышленное письмо для просмотра интерфейса"); true }
            list.addView(line)
        }
        if (page.messages.isEmpty()) list.addView(label("Здесь пока нет писем", 18f, secondary))
        if (page.hasMore && !demo) list.addView(button("Загрузить ещё") {
            val selected = account!!; val count = page.nextOffset
            status.text = "Загрузка…"
            task({ repository(selected).messages(folder, count, query, filter == "unread", filter == "important", filter.takeIf { it == "news" || it == "social" }.orEmpty(), filter == "attachments") }, { next ->
                page = next.copy(messages = (page.messages + next.messages).distinctBy { it.ref.mid }); inbox(false)
            })
        })
        if (!demo) list.addView(button("Обновить") { inbox() })
        fillScroll(list)
    }

    private fun drawer() {
        val overlay = FrameLayout(this).apply { setBackgroundColor(0x99000000.toInt()); setOnClickListener { frame.removeView(this) } }
        val menu = vertical().apply { setBackgroundColor(drawerColor); isClickable = true; setPadding(0, dp(16), 0, dp(16)) }
        val own = profiles[account?.id] ?: page.messages.firstOrNull { it.senderEmail.equals(account?.email, true) }
        val header = FrameLayout(this).apply { setPadding(0, dp(6), 0, dp(4)) }
        val profile = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
        fun profileHeader(value: MailSummary) {
            profile.removeAllViews()
            profile.addView(avatar(value, 64), LinearLayout.LayoutParams(dp(64), dp(64)))
            profile.addView(text(if (demo) "Предпросмотр" else value.from, 15f).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(13), dp(8), 0) })
            profile.addView(text(if (demo) "Тестовый аккаунт" else account?.email.orEmpty(), 15f, Color.rgb(164, 170, 186)).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(2), dp(8), dp(19)) })
        }
        profileHeader(own ?: MailSummary(MailRef("", ""), if (demo) "Алексей Иванов" else account?.email.orEmpty(), "", 0, false, false, false))
        val selected = account
        if (!demo && selected != null && selected.id !in profiles) task({ repository(selected).accountProfile() }, { value ->
            profiles[selected.id] = value
            profileHeader(value)
        }, { /* The mailbox remains usable if its optional profile is unavailable. */ })
        header.addView(profile, FrameLayout.LayoutParams(-1, -2))
        header.addView(actionIcon("Аккаунты и добавление ящика", MailIcon.ADD) { frame.removeView(overlay); accountPicker() }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { topMargin = dp(12); rightMargin = dp(20) })
        menu.addView(header)
        fun item(title: String, icon: MailIcon, selected: Boolean = false, blue: Boolean = false, unread: Int = 0, indent: Int = 0, expand: (() -> Unit)? = null, click: () -> Unit) {
            val entry = row().apply {
                minimumHeight = dp(43); setPadding(dp(12 + indent * 16), 0, dp(16), 0)
                if (selected) background = shape(Color.rgb(39, 49, 72), 24)
                setOnClickListener { frame.removeView(overlay); click() }
            }
            entry.addView(ImageView(this).apply { setImageDrawable(MailIconDrawable(icon, if (blue) Color.rgb(66, 174, 218) else Color.rgb(177, 183, 197), filled = true)) }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(14) })
            entry.addView(text(title, 17f), LinearLayout.LayoutParams(0, -2, 1f))
            if (unread > 0) entry.addView(text(unread.toString(), 12f, Color.rgb(177, 183, 197)))
            if (expand != null) entry.addView(actionIcon("Вложенные папки: $title", MailIcon.CHEVRON, Color.rgb(177, 183, 197), expand).apply { setPadding(dp(7), dp(7), dp(7), dp(7)) }, LinearLayout.LayoutParams(dp(32), dp(32)))
            menu.addView(entry, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(8); rightMargin = dp(8) })
        }
        fun view(filterName: String) { folder = "INBOX"; filter = filterName; query = ""; inbox() }
        item("Входящие", MailIcon.INBOX, folder == "INBOX" && filter.isBlank(), true) { view("") }
        item("Рассылки", MailIcon.NEWS, filter == "news", true) { view("news") }
        item("Социальные сети", MailIcon.SOCIAL, filter == "social", true) { view("social") }
        item("С вложениями", MailIcon.ATTACHMENT, filter == "attachments", true) { view("attachments") }
        menu.addView(label("Папки", 14f, Color.rgb(164, 170, 186), true).apply { setPadding(dp(16), dp(24), dp(12), dp(10)) })
        val items = if (demo) listOf(MailFolder("sent", "Отправленные", 0, listOf("sent")), MailFolder("trash", "Удалённые", 0, listOf("trash")), MailFolder("spam", "Спам", 0, listOf("spam")), MailFolder("draft", "Черновики", 0, listOf("draft"))) else folders.filterNot { it.name == "INBOX" }
        val order = listOf("sent", "trash", "spam", "draft", "outbox", "template")
        val seen = mutableSetOf<String>()
        fun folderItem(entry: MailFolder, indent: Int) {
            if (!seen.add(entry.name)) return
            if (entry.attributes.firstOrNull() == "outbox" && entry.total == 0) return
            val icon = when (entry.attributes.firstOrNull()) { "sent" -> MailIcon.SENT; "trash" -> MailIcon.TRASH; "spam" -> MailIcon.SPAM; "draft", "drafts" -> MailIcon.DRAFT; else -> MailIcon.FOLDER }
            val children = items.filter { it.parent == entry.name }
            val expand: (() -> Unit)? = if (children.isEmpty()) null else { {
                if (!expandedFolders.add(entry.name)) expandedFolders.remove(entry.name)
                frame.removeView(overlay); drawer()
            } }
            item(entry.label, icon, folder == entry.name && filter.isBlank(), unread = entry.unread, indent = indent, expand = expand) { folder = entry.name; filter = ""; query = ""; inbox() }
            if (entry.name in expandedFolders) children.forEach { folderItem(it, indent + 1) }
        }
        items.filter { it.parent.isBlank() || items.none { parent -> parent.name == it.parent } }
            .sortedBy { entry -> order.indexOf(entry.attributes.firstOrNull()).let { if (it < 0) 99 else it } }
            .forEach { folderItem(it, 0) }
        menu.addView(View(this), LinearLayout.LayoutParams(-1, dp(18)))
        item("Важные", MailIcon.IMPORTANT, filter == "important") { view("important") }
        item("Непрочитанные", MailIcon.UNREAD, filter == "unread") { view("unread") }
        menu.addView(View(this), LinearLayout.LayoutParams(-1, dp(18)))
        item("Управление рассылками", MailIcon.NEWS) { mailingSenders() }
        item("Настройки", MailIcon.SETTINGS) { settings() }
        item("Выход", MailIcon.LOGOUT) { confirmLogout() }
        item("О приложении", MailIcon.INFO) { notice("Я.Почта Lite 0.1.0\nЛёгкий клиент почты и аккаунтов") }
        val scroll = ScrollView(this).apply { addView(menu); isVerticalScrollBarEnabled = false }
        overlay.addView(scroll, FrameLayout.LayoutParams(minOf(dp(320), (resources.displayMetrics.widthPixels * 0.78).toInt()), -1))
        frame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun mailingSenders() {
        val preview = page.messages
        base("mailings"); toolbar("Управление рассылками", true)
        status = statusLabel(); column.addView(status)
        val content = vertical()
        content.addView(label("Выберите отправителя, чтобы посмотреть его письма", 13f, secondary))
        fun show(messages: List<MailSummary>) {
            messages.distinctBy { it.senderEmail.ifBlank { it.from } }.forEach { sender ->
                content.addView(button(sender.from) {
                    folder = "INBOX"; filter = "news"
                    query = if (sender.senderEmail.isBlank()) sender.from else "from:\"${sender.senderEmail.replace("\"", "")}\""
                    inbox()
                })
            }
            if (messages.isEmpty()) content.addView(label("Рассылок пока нет", color = secondary))
        }
        if (demo) show(preview) else {
            status.text = "Загрузка рассылок…"
            task({ repository(account!!).messages("INBOX", category = "news") }, { result -> status.text = ""; show(result.messages) }, { error -> status.text = fail(error) })
        }
        fillScroll(content)
    }

    private fun dateSearch() {
        val now = Calendar.getInstance()
        DatePickerDialog(this, { _, year, month, day -> query = String.format(Locale.ROOT, "date:%04d-%02d-%02d", year, month + 1, day); inbox() }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun accountPicker() {
        if (demo) { login(); return }
        val accounts = storage.accounts()
        val names = accounts.map { it.email }.toTypedArray() + "Добавить аккаунт"
        AlertDialog.Builder(this).setTitle("Аккаунты").setItems(names) { _, position ->
            if (position == accounts.size) login() else if (!accounts[position].hasWebSession) login("Для этого аккаунта нужно войти через веб-почту") else {
                account = accounts[position]; storage.activeId = account!!.id; folder = "INBOX"; query = ""; filter = ""; folders = emptyList(); page = MailPage(emptyList(), false); inbox()
            }
        }.setNegativeButton("Закрыть", null).show()
    }
    private fun search() {
        val field = field("Тема, отправитель или текст", query)
        AlertDialog.Builder(this).setTitle("Поиск в текущей папке").setView(field).setPositiveButton("Найти") { _, _ -> query = field.text.toString().trim(); inbox() }.setNegativeButton("Отмена", null).show()
    }
    private fun openMessage(ref: MailRef) {
        if (demo) {
            val summary = page.messages.find { it.ref == ref }!!
            reader(MailBody(summary, "Демонстрационный получатель", "", "Это вымышленное письмо. Здесь появится текст вашей почты после подключения аккаунта.", null, emptyList(), "")); return
        }
        val selected = account!!
        base("loading"); toolbar("Письмо", true); column.addView(label("Загрузка письма…", color = secondary))
        task({ repository(selected).body(ref) }, { body ->
            reader(body)
            if (body.summary.unread) {
                task({ repository(selected).flag(ref, MailFlag.READ, true) }, {
                    getSystemService(NotificationManager::class.java).cancel(selected.id + ":" + ref.folder, ref.mid.hashCode())
                }, { notice("Письмо открыто, но отметку прочитанности не удалось сохранить. Обновите список позднее.") })
            }
        }, { error -> inbox(false); notice(fail(error)) })
    }
    private fun reader(body: MailBody) {
        base("reader")
        toolbar("Письмо", true, listOf(Triple("Действия", MailIcon.MORE) { if (!demo) messageActions(body.summary) }))
        val content = vertical()
        content.addView(label(body.summary.subject, 23f, bold = true))
        content.addView(label(body.summary.from, 18f, bold = true))
        if (body.summary.senderEmail.isNotBlank()) content.addView(label(body.summary.senderEmail, 13f, secondary))
        content.addView(label("Кому: ${body.to}" + if (body.cc.isNotBlank()) "\nКопия: ${body.cc}" else "", 13f, secondary))
        content.addView(label(DateFormat.format("d MMMM yyyy, HH:mm", body.summary.date).toString(), 13f, secondary))
        if (body.html != null) {
            content.addView(label("Внешние изображения и скрипты отключены", 12f, secondary))
            val view = WebView(this)
            web = view
            view.setBackgroundColor(Color.WHITE)
            view.settings.apply { javaScriptEnabled = false; allowFileAccess = false; allowContentAccess = false; blockNetworkLoads = true; domStorageEnabled = false }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    if (request.hasGesture() && url.scheme in listOf("https", "http", "mailto")) {
                        AlertDialog.Builder(this@MainActivity).setMessage("Открыть ссылку во внешнем приложении?\n${url.host ?: "Почтовый адрес"}")
                            .setPositiveButton("Открыть") { _, _ -> external(url.toString()) }.setNegativeButton("Отмена", null).show()
                    }
                    return true
                }
            }
            view.loadDataWithBaseURL(null, "<html><head><meta name='viewport' content='width=device-width, initial-scale=1'><style>body{font-family:sans-serif;overflow-wrap:anywhere;margin:16px}img{max-width:100%;height:auto}table{max-width:100%}</style></head><body>${body.html}</body></html>", "text/html", "UTF-8", null)
            content.addView(view, LinearLayout.LayoutParams(-1, dp(480)))
        } else content.addView(label(body.text.ifBlank { "Письмо не содержит текста" }).apply { setTextIsSelectable(true) })
        body.attachments.forEach { attachment -> content.addView(button("↓  ${attachment.name}") { download(body.summary.ref, attachment) }) }
        content.addView(button("Ответить") { prepareReply(body, false) })
        content.addView(button("Ответить всем") { prepareReply(body, true) })
        content.addView(button("Переслать") { compose(ComposeDraft(subject = "Fwd: ${body.summary.subject}", body = "\n\n— Пересылаемое письмо —\n${body.text}")) })
        fillScroll(content)
    }

    private fun prepareReply(body: MailBody, all: Boolean) {
        if (demo) { compose(ComposeDraft(subject = "Re: ${body.summary.subject}")); return }
        val selected = account!!
        task({
            val raw = repository(selected).replyAddresses(body.summary.ref, all)
            ComposeDraft(to = raw.first, cc = raw.second, subject = if (body.summary.subject.startsWith("Re:", true)) body.summary.subject else "Re: ${body.summary.subject}",
                body = "\n\n${body.text.lines().joinToString("\n") { "> $it" }}", replyId = body.messageId)
        }, { compose(it) })
    }

    private fun messageActions(summary: MailSummary) {
        val selected = account ?: return
        AlertDialog.Builder(this).setTitle("Действия с письмом").setItems(arrayOf(
            if (summary.unread) "Пометить прочитанным" else "Пометить непрочитанным",
            if (summary.important) "Убрать из важных" else "Отметить важным", "Переместить в папку")) { _, position ->
            when (position) {
                0 -> task({ repository(selected).flag(summary.ref, MailFlag.READ, summary.unread) }, { inbox() })
                1 -> task({ repository(selected).flag(summary.ref, MailFlag.IMPORTANT, !summary.important) }, { inbox() })
                2 -> {
                    val targets = folders.filterNot { it.name == summary.ref.folder }
                    AlertDialog.Builder(this).setTitle("Переместить в папку").setItems(targets.map { it.label }.toTypedArray()) { _, index ->
                        task({ repository(selected).move(summary.ref, targets[index].name) }, { inbox() })
                    }.setNegativeButton("Отмена", null).show()
                }
            }
        }.setNegativeButton("Закрыть", null).show()
    }

    private fun compose(draft: ComposeDraft = ComposeDraft()) {
        if (sending) return
        base("compose")
        val draftSignature = draft.signature ?: if (demo) "Алексей (подпись)" else storage.signature(account!!.id)
        val content = vertical()
        val to = field("Кому", draft.to).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS }
        val cc = field("Копия", draft.cc).apply { inputType = to.inputType }
        val bcc = field("Скрытая копия", draft.bcc).apply { inputType = to.inputType }
        val subject = field("Тема", draft.subject)
        val bodyInput = field("Текст письма", draft.body, true).apply { minLines = 6; gravity = Gravity.TOP }
        val signature = field("Подпись", draftSignature, true).apply { background = shape(Color.rgb(27, 27, 27), 8) }
        signature.setText(draftSignature)
        var uncertain = draft.uncertain
        editor = { ComposeDraft(to.text.toString(), cc.text.toString(), bcc.text.toString(), subject.text.toString(), bodyInput.text.toString(), draft.replyId, uncertain, signature.text.toString()) }
        editorAccount = if (demo) null else account?.id
        val sendAction: () -> Unit = send@{
            if (demo) { notice("Отправка недоступна в предпросмотре"); return@send }
            if (sending) return@send
            val current = editor!!.invoke()
            try {
                val recipients = javax.mail.internet.InternetAddress.parse(current.to, true)
                require(recipients.isNotEmpty()) { "Укажите получателя" }
                recipients.forEach { it.validate() }
                javax.mail.internet.InternetAddress.parse(current.cc, true).forEach { it.validate() }
                javax.mail.internet.InternetAddress.parse(current.bcc, true).forEach { it.validate() }
            } catch (_: javax.mail.internet.AddressException) { notice("Проверьте адреса получателей"); return@send }
            catch (error: IllegalArgumentException) { notice(error.message ?: "Укажите получателя"); return@send }
            val selected = account!!
            AlertDialog.Builder(this).setTitle(if (uncertain) "Проверили результат прошлой отправки?" else "Отправить письмо?")
                .setMessage(if (uncertain) "Предыдущий запрос мог дойти до сервера. Проверьте Отправленные перед повтором, чтобы не создать дубликат." else "Кому: ${current.to}\n${current.subject.ifBlank { "Без темы" }}")
                .setNegativeButton("Отмена", null).setPositiveButton("Отправить") { _, _ ->
                    sending = true; uncertain = true; saveEditor()
                    status.text = "Отправка… Не закрывайте экран."
                    task({ repository(selected).send(current, signature.text.toString()) }, {
                        sending = false; editor = null; editorAccount = null
                        storage.clearDraft(selected.id); Toast.makeText(this, "Письмо принято веб-почтой", Toast.LENGTH_LONG).show(); inbox()
                    }, { error -> sending = false; status.text = "Результат не подтверждён. Проверьте Отправленные перед повторной отправкой."; notice(fail(error)) })
                }.show()
        }
        val bar = row()
        bar.addView(actionIcon("Закрыть письмо", MailIcon.CLOSE) { goBack() })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(actionIcon("Параметры письма", MailIcon.MORE) {
            AlertDialog.Builder(this).setItems(arrayOf("Копия и скрытая копия", "Сохранить подпись")) { _, index ->
                if (index == 0) { (cc.parent as View).visibility = View.VISIBLE; (bcc.parent as View).visibility = View.VISIBLE }
                else if (!demo) { storage.setSignature(account!!.id, signature.text.toString()); Toast.makeText(this, "Подпись сохранена", Toast.LENGTH_SHORT).show() }
            }.show()
        })
        bar.addView(button("Отправить", sendAction).apply {
            contentDescription = "Отправить"; background = shape(Color.rgb(74, 52, 0), 24)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); minHeight = 0
        }, LinearLayout.LayoutParams(dp(112), dp(36)).apply { rightMargin = dp(12) })
        column.addView(bar, LinearLayout.LayoutParams(-1, dp(50)))
        column.addView(View(this).apply { setBackgroundColor(Color.rgb(29, 29, 31)) }, LinearLayout.LayoutParams(-1, dp(1)))
        status = statusLabel(if (draft.uncertain) "Предыдущая отправка не подтверждена. Проверьте Отправленные перед повтором." else if (demo) "Предпросмотр редактора" else "")
        column.addView(status)
        fun inputRow(name: String, input: EditText, trailing: View? = null): LinearLayout = row().apply {
            addView(text(name, 14f, secondary), LinearLayout.LayoutParams(dp(36), -2))
            addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            if (trailing != null) addView(trailing)
            setPadding(dp(16), 0, dp(8), 0)
        }
        to.hint = ""; cc.hint = ""; bcc.hint = ""; subject.hint = "Тема письма"
        val toRow = inputRow("Кому", to, actionIcon("Копия и скрытая копия", MailIcon.CHEVRON) { cc.visibility = View.VISIBLE; bcc.visibility = View.VISIBLE; (cc.parent as View).visibility = View.VISIBLE; (bcc.parent as View).visibility = View.VISIBLE }.apply { layoutParams = LinearLayout.LayoutParams(dp(32), dp(40)); setPadding(dp(8), dp(10), dp(8), dp(10)) })
        content.addView(toRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        content.addView(inputRow("Копия", cc).apply { visibility = if (draft.cc.isBlank()) View.GONE else View.VISIBLE })
        content.addView(inputRow("Скрытая", bcc).apply { visibility = if (draft.bcc.isBlank()) View.GONE else View.VISIBLE })
        content.addView(inputRow("Тема", subject))
        bodyInput.setPadding(dp(16), dp(12), dp(16), dp(12)); bodyInput.minLines = 1; bodyInput.minimumHeight = dp(42)
        content.addView(bodyInput)
        val signatureBox = FrameLayout(this).apply {
            background = shape(this@MainActivity.background, 8).apply { setStroke(dp(1), Color.rgb(66, 66, 68)) }
            setPadding(0, 0, 0, 0)
        }
        signature.background = null; signature.minLines = 3; signature.minimumHeight = dp(88); signature.gravity = Gravity.TOP
        signature.setPadding(dp(16), dp(12), dp(40), dp(12))
        signatureBox.addView(signature, FrameLayout.LayoutParams(-1, -2))
        signatureBox.addView(actionIcon("Настроить подпись", MailIcon.MORE) {
            if (demo) return@actionIcon
            AlertDialog.Builder(this).setItems(arrayOf("Сохранить подпись", "Очистить подпись")) { _, index ->
                if (index == 1) signature.text.clear()
                storage.setSignature(account!!.id, signature.text.toString())
            }.show()
        }, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP or Gravity.END).apply { rightMargin = dp(2); topMargin = dp(2) })
        content.addView(signatureBox, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(6); rightMargin = dp(6); topMargin = dp(8) })
        fillScroll(content)
    }

    private fun settings() {
        base("settings"); toolbar("Настройки", true)
        val content = vertical()
        content.addView(label("Уведомления", 20f, bold = true))
        val toggle = CheckBox(this).apply {
            text = "Проверять новую почту в фоне"; setTextColor(Color.WHITE); setPadding(dp(16), dp(12), dp(16), dp(12)); isChecked = storage.notifications
            setOnCheckedChangeListener { _, checked ->
                if (demo) { if (checked) { isChecked = false; notice("Сначала подключите почту") }; return@setOnCheckedChangeListener }
                if (checked && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    isChecked = false; permissions.launch(Manifest.permission.POST_NOTIFICATIONS); return@setOnCheckedChangeListener
                }
                storage.notifications = checked; MailSyncJob.schedule(this@MainActivity)
            }
        }
        content.addView(toggle)
        content.addView(label("Периодическая проверка примерно раз в 15 минут. Android может задерживать её при энергосбережении. Мгновенная доставка ещё не подключена.", 14f, secondary))
        content.addView(button("Аккаунты") { accountPicker() })
        content.addView(label("Черновики в этой сборке хранятся локально. Категории, управление рассылками и серверные подписи будут подключены на следующих этапах.", 14f, secondary))
        if (!demo) content.addView(button("Выйти из аккаунта на этом устройстве") { confirmLogout() })
        fillScroll(content)
    }
    private fun confirmLogout() {
        if (demo) { login(); return }
            AlertDialog.Builder(this).setMessage("Удалить с этого устройства аккаунт, его кэш и локальный черновик? Письма на сервере останутся.")
                .setPositiveButton("Выйти") { _, _ ->
                    val selected = account!!; storage.removeAccount(selected.id)
                    getSystemService(NotificationManager::class.java).activeNotifications.filter { it.tag?.startsWith(selected.id) == true }
                        .forEach { getSystemService(NotificationManager::class.java).cancel(it.tag, it.id) }
                    account = storage.accounts().firstOrNull(); folders = emptyList(); page = MailPage(emptyList(), false)
                    MailSyncJob.schedule(this); if (account?.hasWebSession != true) login() else { folder = "INBOX"; inbox() }
                }.setNegativeButton("Отмена", null).show()
    }

    private fun download(ref: MailRef, attachment: MailAttachment) {
        if (demo) return
        val selected = account!!
        task({ repository(selected).attachment(ref, attachment.index) }, { bytes ->
            attachmentBytes = bytes
            saveAttachment.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = attachment.type.substringBefore(';').ifBlank { "application/octet-stream" }
                putExtra(Intent.EXTRA_TITLE, attachment.name.substringAfterLast('/').substringAfterLast('\\'))
            })
        })
    }
    private fun external(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: android.content.ActivityNotFoundException) { notice("На устройстве нет приложения для открытия этой ссылки") }
    }
    private fun openNotification(intent: Intent) {
        if (!intent.hasExtra("mid") || openingNotification) return
        val selected = storage.accounts().find { it.id == intent.getStringExtra("account") } ?: return
        openingNotification = true
        account = selected; demo = false; storage.activeId = selected.id
        folder = intent.getStringExtra("folder") ?: "INBOX"
        val ref = MailRef(folder, intent.getStringExtra("mid") ?: return)
        intent.removeExtra("mid"); openMessage(ref); openingNotification = false
    }
    private fun goBack() {
        if (sending) { notice("Идёт отправка. Дождитесь результата."); return }
        if (frame.childCount > 1) { frame.removeViewAt(frame.childCount - 1); return }
        if (screen == "compose") { saveEditor(); inbox(); return }
        if (screen in listOf("reader", "settings", "loading", "mailings")) { inbox(); return }
        if (screen == "login" && account?.hasWebSession == true) { inbox(); return }
        moveTaskToBack(true)
    }
}
