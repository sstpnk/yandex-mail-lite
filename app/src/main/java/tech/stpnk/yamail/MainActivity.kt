package tech.stpnk.yamail

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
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
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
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
    private val background = Color.rgb(17, 17, 17)
    private val secondary = Color.rgb(153, 153, 160)
    private val drawerColor = Color.rgb(44, 54, 76)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        storage = MailStorage(this)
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
    override fun onDestroy() { web?.destroy(); worker.shutdownNow(); super.onDestroy() }

    private fun saveEditor() {
        val id = editorAccount ?: return
        editor?.let { storage.saveDraft(id, it()) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun shape(color: Int, radius: Int = 0) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun label(text: String, size: Float = 16f, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(16), dp(10), dp(16), dp(10))
    }
    private fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun button(title: String, action: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; minHeight = dp(48); setOnClickListener { action() }
    }
    private fun actionIcon(title: String, icon: String, action: () -> Unit) = TextView(this).apply {
        text = icon; textSize = 25f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        contentDescription = title; isFocusable = true; setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(52))
    }
    private fun field(hint: String, value: String = "", multiline: Boolean = false) = EditText(this).apply {
        this.hint = hint; setText(value); textSize = 16f; setTextColor(Color.WHITE); setHintTextColor(secondary)
        setPadding(dp(16), dp(12), dp(16), dp(12)); isSingleLine = !multiline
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
    private fun toolbar(title: String, back: Boolean = false, actions: List<Triple<String, String, () -> Unit>> = emptyList()) {
        val bar = row()
        bar.addView(actionIcon(if (back) "Назад" else "Открыть меню", if (back) "‹" else "☰") { if (back) goBack() else drawer() })
        bar.addView(label(title, 20f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, dp(54), 1f))
        actions.forEach { (name, icon, click) -> bar.addView(actionIcon(name, icon, click)) }
        column.addView(bar)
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
        status = label("", color = secondary); content.addView(status)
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
        val title = when (filter) { "unread" -> "Непрочитанные"; "important" -> "Важные"; else -> folders.find { it.name == folder }?.label ?: "Входящие" }
        toolbar(title, actions = listOf(Triple("Поиск", "⌕") { search() }, Triple("Написать", "✎") { if (demo) compose() else compose(storage.draft(account!!.id)) }))
        status = label(if (demo) "Предпросмотр · вымышленные письма" else account?.email ?: "", 13f, secondary)
        column.addView(status)
        if (query.isNotBlank()) column.addView(button("Поиск: $query  ×") { query = ""; inbox() })
        if (demo) {
            val now = System.currentTimeMillis()
            page = MailPage(listOf(
                MailSummary(MailRef("INBOX", "demo-2"), "Алексей Иванов", "Встреча и материалы", now, true, true, true),
                MailSummary(MailRef("INBOX", "demo-1"), "Команда проекта", "Итоги недели", now - 86_400_000, false, false, false)), false)
            renderMessages(); return
        }
        val selected = account ?: run { login(); return }
        if (load) {
            if (query.isBlank() && filter.isBlank()) storage.cached(selected.id, folder)?.let { page = it; renderMessages(); status.text = "Сохранённый список · обновление…" }
            val loading = label("Загрузка писем…", color = secondary)
            if (column.childCount < 3) column.addView(loading)
            val target = folder; val search = query; val currentFilter = filter
            task({
                val repository = repository(selected)
                val items = repository.folders()
                val result = repository.messages(target, query = search, unread = currentFilter == "unread", important = currentFilter == "important")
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
                if (column.childCount < 4) column.addView(button("Повторить") { inbox() })
            })
        } else renderMessages()
    }

    private fun renderMessages() {
        while (column.childCount > (if (query.isBlank()) 2 else 3)) column.removeViewAt(column.childCount - 1)
        val list = vertical()
        var lastGroup = ""
        for (message in page.messages) {
            val group = dateGroup(message.date)
            if (group != lastGroup) { list.addView(label(group, 16f, secondary, true).apply { setBackgroundColor(Color.rgb(31, 33, 35)) }); lastGroup = group }
            val line = row().apply { minimumHeight = dp(104); setPadding(dp(12), dp(12), dp(12), dp(12)); if (message.important) setBackgroundColor(Color.rgb(54, 39, 35)) }
            val avatar = TextView(this).apply {
                text = message.from.take(1).uppercase(); textSize = 24f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
                background = shape(if (message.unread) Color.rgb(57, 153, 199) else drawerColor, 24)
                contentDescription = if (message.unread) "Непрочитанное письмо" else "Прочитанное письмо"
            }
            line.addView(avatar, LinearLayout.LayoutParams(dp(44), dp(44)))
            val text = vertical()
            val heading = row()
            heading.addView(label((if (message.important) "▰ " else "") + message.from, 16f, bold = message.unread).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            heading.addView(label(SimpleDateFormat("d MMM", Locale("ru")).format(Date(message.date)), 12f, secondary).apply { setPadding(0, 0, 0, 0) })
            text.addView(heading)
            text.addView(label(message.subject, 16f, bold = message.unread).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(16), 0, 0, dp(6)) })
            if (message.snippet.isNotBlank()) text.addView(label(message.snippet, 14f, secondary).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(16), 0, 0, dp(4)) })
            if (message.count > 1) text.addView(label("Писем в цепочке: ${message.count}", 12f, secondary))
            if (message.attachment) text.addView(label("⌕ Вложение", 13f, secondary).apply { setPadding(dp(16), 0, 0, 0) })
            line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            line.setOnClickListener { openMessage(message.ref) }
            line.setOnLongClickListener { if (!demo) messageActions(message) else notice("Это вымышленное письмо для просмотра интерфейса"); true }
            list.addView(line)
        }
        if (page.messages.isEmpty()) list.addView(label("Здесь пока нет писем", 20f, secondary))
        if (page.hasMore && !demo) list.addView(button("Загрузить ещё") {
            val selected = account!!; val count = page.nextOffset
            status.text = "Загрузка…"
            task({ repository(selected).messages(folder, count, query, filter == "unread", filter == "important") }, { next ->
                page = next.copy(messages = (page.messages + next.messages).distinctBy { it.ref.mid }); inbox(false)
            })
        })
        if (!demo) list.addView(button("Обновить") { inbox() })
        fillScroll(list)
    }

    private fun dateGroup(time: Long): String {
        val now = java.util.Calendar.getInstance()
        val date = java.util.Calendar.getInstance().apply { timeInMillis = time }
        if (now.get(java.util.Calendar.YEAR) == date.get(java.util.Calendar.YEAR) && now.get(java.util.Calendar.DAY_OF_YEAR) == date.get(java.util.Calendar.DAY_OF_YEAR)) return "Сегодня"
        now.add(java.util.Calendar.DAY_OF_YEAR, -1)
        if (now.get(java.util.Calendar.YEAR) == date.get(java.util.Calendar.YEAR) && now.get(java.util.Calendar.DAY_OF_YEAR) == date.get(java.util.Calendar.DAY_OF_YEAR)) return "Вчера"
        return SimpleDateFormat("LLLL yyyy", Locale("ru")).format(Date(time)).replaceFirstChar { it.titlecase(Locale("ru")) }
    }

    private fun drawer() {
        val overlay = FrameLayout(this).apply { setBackgroundColor(0x99000000.toInt()); setOnClickListener { frame.removeView(this) } }
        val menu = vertical().apply { setBackgroundColor(drawerColor); setPadding(0, dp(16), 0, dp(20)); isClickable = true }
        menu.addView(label(if (demo) "Предпросмотр" else account?.email ?: "Аккаунты", 20f, bold = true))
        menu.addView(button("Аккаунты и добавление ящика") { frame.removeView(overlay); accountPicker() })
        fun item(title: String, click: () -> Unit) { menu.addView(label(title, 19f).apply { minimumHeight = dp(50); setOnClickListener { frame.removeView(overlay); click() } }) }
        item("✉  Входящие") { folder = "INBOX"; filter = ""; query = ""; inbox() }
        item("▰  Важные") { folder = "INBOX"; filter = "important"; query = ""; inbox() }
        item("✉  Непрочитанные") { folder = "INBOX"; filter = "unread"; query = ""; inbox() }
        menu.addView(label("Папки", color = secondary, bold = true))
        folders.filterNot { it.name.equals("INBOX", true) }.forEach { entry ->
            item(entry.label + if (entry.unread > 0) "   ${entry.unread}" else "") { folder = entry.name; filter = ""; query = ""; inbox() }
        }
        item("⚙  Настройки") { settings() }
        item("О приложении") { notice("Я.Почта Lite 0.1.0\nНативный клиент без рекламы и телеметрии.\n\nЭто первая сборка. Категории рассылок и социальных сетей, серверные подписи и мгновенные уведомления ещё не подключены.") }
        val scroll = ScrollView(this).apply { addView(menu) }
        overlay.addView(scroll, FrameLayout.LayoutParams(minOf(dp(340), (resources.displayMetrics.widthPixels * 0.83).toInt()), -1))
        frame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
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
        toolbar("Письмо", true, listOf(Triple("Действия", "⋮") { if (!demo) messageActions(body.summary) }))
        val content = vertical()
        content.addView(label(body.summary.subject, 23f, bold = true))
        content.addView(label(body.summary.from, 18f, bold = true))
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
        val text = field("Текст письма", draft.body, true).apply { minLines = 6; gravity = Gravity.TOP }
        val signature = field("Подпись", draftSignature, true).apply { background = shape(Color.rgb(27, 27, 27), 8) }
        signature.setText(draftSignature)
        var uncertain = draft.uncertain
        editor = { ComposeDraft(to.text.toString(), cc.text.toString(), bcc.text.toString(), subject.text.toString(), text.text.toString(), draft.replyId, uncertain, signature.text.toString()) }
        editorAccount = if (demo) null else account?.id
        toolbar("Новое письмо", true, listOf(Triple("Отправить", "➤") {
            if (demo) { notice("Отправка недоступна в предпросмотре"); return@Triple }
            if (sending) return@Triple
            val current = editor!!.invoke()
            try {
                val recipients = javax.mail.internet.InternetAddress.parse(current.to, true)
                require(recipients.isNotEmpty()) { "Укажите получателя" }
                recipients.forEach { it.validate() }
                javax.mail.internet.InternetAddress.parse(current.cc, true).forEach { it.validate() }
                javax.mail.internet.InternetAddress.parse(current.bcc, true).forEach { it.validate() }
            } catch (_: javax.mail.internet.AddressException) { notice("Проверьте адреса получателей"); return@Triple }
            catch (error: IllegalArgumentException) { notice(error.message ?: "Укажите получателя"); return@Triple }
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
        }))
        status = label(if (draft.uncertain) "Предыдущая отправка не подтверждена. Проверьте Отправленные перед повтором." else if (demo) "Предпросмотр редактора" else "Черновик сохраняется на этом телефоне", 13f, secondary)
        column.addView(status)
        content.addView(to)
        val extra = button("Копия и скрытая копия") { cc.visibility = View.VISIBLE; bcc.visibility = View.VISIBLE }
        content.addView(extra)
        cc.visibility = if (draft.cc.isBlank()) View.GONE else View.VISIBLE
        bcc.visibility = if (draft.bcc.isBlank()) View.GONE else View.VISIBLE
        content.addView(cc); content.addView(bcc); content.addView(subject); content.addView(text)
        content.addView(label("Подпись", 13f, secondary)); content.addView(signature)
        if (!demo) content.addView(button("Сохранить подпись для этого аккаунта") { storage.setSignature(account!!.id, signature.text.toString()); Toast.makeText(this, "Подпись сохранена", Toast.LENGTH_SHORT).show() })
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
        if (!demo) content.addView(button("Выйти из аккаунта на этом устройстве") {
            AlertDialog.Builder(this).setMessage("Удалить с этого устройства аккаунт, его кэш и локальный черновик? Письма на сервере останутся.")
                .setPositiveButton("Выйти") { _, _ ->
                    val selected = account!!; storage.removeAccount(selected.id)
                    getSystemService(NotificationManager::class.java).activeNotifications.filter { it.tag?.startsWith(selected.id) == true }
                        .forEach { getSystemService(NotificationManager::class.java).cancel(it.tag, it.id) }
                    account = storage.accounts().firstOrNull(); folders = emptyList(); page = MailPage(emptyList(), false)
                    MailSyncJob.schedule(this); if (account?.hasWebSession != true) login() else { folder = "INBOX"; inbox() }
                }.setNegativeButton("Отмена", null).show()
        })
        fillScroll(content)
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
        if (screen in listOf("reader", "settings", "loading")) { inbox(); return }
        if (screen == "login" && account?.hasWebSession == true) { inbox(); return }
        moveTaskToBack(true)
    }
}
