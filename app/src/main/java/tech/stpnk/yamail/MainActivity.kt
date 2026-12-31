package tech.stpnk.yamail

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.app.DatePickerDialog
import android.app.TimePickerDialog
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
import java.time.LocalDate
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
    private var unified = false
    private var feed: MailFeed? = null
    private var loadingPage = false
    private var pageFailed = false
    private var mutating = false
    private val selectedMessages = linkedSetOf<MailRef>()
    private lateinit var inboxHeader: LinearLayout
    private lateinit var listContent: LinearLayout
    private lateinit var listScroll: MailScrollView
    private var generation = 0
    private var screen = "login"
    private var demo = false
    private var editor: (() -> ComposeDraft)? = null
    private var editorAccount: String? = null
    private var sending = false
    private var web: WebView? = null
    private var readerSummary: MailSummary? = null
    private class ReaderTranslationState(var original: MailBody, imagesEnabled: Boolean) {
        var result: MailTranslation? = null
        var showTranslated = false
        var languages = emptyList<TranslationLanguage>()
        var source = "auto"
        var target = "ru"
        var busy = false
        var error = ""
        val externalImages = java.util.concurrent.atomic.AtomicBoolean(imagesEnabled)
    }
    private var readerTranslation: ReaderTranslationState? = null
    private var translationDialog: AlertDialog? = null
    private val letterTranslator by lazy { YandexMailTranslator() }
    private var readerThread: MailRef? = null
    private var attachmentBytes: ByteArray? = null
    private var openingNotification = false
    private var refreshSyncStatus: (() -> Unit)? = null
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
    private val pickAttachments = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && screen == "compose" && !sending) {
            val current = editor?.invoke()
            if (current != null) try {
                val data = result.data
                val uris = data?.clipData?.let { clip -> (0 until clip.itemCount).map { clip.getItemAt(it).uri } } ?: listOfNotNull(data?.data)
                val added = uris.distinct().map { uri ->
                    require(uri.scheme == "content") { "Выберите файл через системное окно Android" }
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    var name = "attachment"; var size = 0L
                    contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) { name = cursor.getString(0) ?: name; if (!cursor.isNull(1)) size = cursor.getLong(1) }
                    }
                    require(size in 0..20 * 1024 * 1024) { "Вложение больше 20 МБ" }
                    OutgoingAttachment(name, contentResolver.getType(uri) ?: "application/octet-stream", size.toInt(), uri.toString())
                }
                require((current.attachments + added).sumOf { it.size.toLong() } <= 25 * 1024 * 1024) { "Общий размер вложений больше 25 МБ" }
                val next = current.copy(attachments = current.attachments + added)
                account?.let { storeLocalDraft(it.id, next) }; compose(next)
            } catch (error: Exception) { notice(if (error is SecurityException) "Не удалось сохранить доступ к файлу. Выберите его из другого источника." else fail(error)) }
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
            unified = state?.getBoolean("unified") == true && accounts.count { it.hasWebSession } > 1
            if (account?.hasWebSession != true) login()
            else if (state?.getString("screen") == "compose") compose(loadLocalDraft(account!!.id)) else inbox()
            if (account?.hasWebSession == true && intent.hasExtra("mid")) openNotification(intent)
        } catch (_: java.security.GeneralSecurityException) {
            login("Android не смог открыть защищённое хранилище. Данные не удалены.")
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); openNotification(intent) }
    override fun onResume() {
        super.onResume()
        try { scheduleMailSync() }
        catch (_: java.security.GeneralSecurityException) { /* Login reports unavailable credential storage. */ }
        catch (_: IllegalStateException) { /* Settings exposes the missing task and allows a retry. */ }
        if (screen == "settings") refreshSyncStatus?.invoke()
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
        saveEditor(); outState.putString("screen", screen); outState.putString("folder", folder); outState.putBoolean("unified", unified)
        super.onSaveInstanceState(outState)
    }
    override fun onPause() { saveEditor(); super.onPause() }
    override fun onDestroy() { translationDialog?.dismiss(); web?.destroy(); images.close(); worker.shutdownNow(); super.onDestroy() }

    private fun saveEditor() {
        val id = editorAccount ?: return
        editor?.let { storeLocalDraft(id, it()) }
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
        translationDialog?.dismiss(); translationDialog = null; refreshSyncStatus = null
        generation++; loadingPage = false; mutating = false
        if (name != "reader" && name != "loading") readerTranslation = null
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
    private fun toolbar(title: String, back: Boolean = false, actions: List<Triple<String, MailIcon, () -> Unit>> = emptyList(), target: LinearLayout = column) {
        val bar = row().apply { setBackgroundColor(this@MainActivity.background) }
        bar.addView(actionIcon(if (back) "Назад" else "Открыть меню", if (back) MailIcon.BACK else MailIcon.MENU) { if (back) goBack() else drawer() })
        bar.addView(text(title, 18f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        actions.forEach { (name, icon, click) -> bar.addView(actionIcon(name, icon, action = click)) }
        target.addView(bar)
        target.addView(View(this).apply { setBackgroundColor(Color.rgb(48, 48, 50)) }, LinearLayout.LayoutParams(-1, dp(1)))
    }
    private fun notice(text: String) { AlertDialog.Builder(this).setMessage(text).setPositiveButton("Понятно", null).show() }
    protected open fun latestRelease(): AppRelease? = ReleaseUpdates.latest()
    private fun about() {
        val dialog = AlertDialog.Builder(this).setMessage(getString(R.string.about_message, BuildConfig.VERSION_NAME))
            .setNeutralButton("Обновить", null).setPositiveButton("Понятно", null).create()
        dialog.show()
        val update = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        update.setOnClickListener {
            update.isEnabled = false; update.text = "Проверка…"
            task({ latestRelease() }, { release ->
                if (!dialog.isShowing) return@task
                update.isEnabled = true; update.text = "Обновить"
                when {
                    release == null -> notice("Опубликованных релизов пока нет")
                    !ReleaseUpdates.newer(release.version, BuildConfig.VERSION_NAME) -> notice("У вас актуальная версия: ${BuildConfig.VERSION_NAME}")
                    else -> AlertDialog.Builder(this).setTitle("Доступна Я.Почта ${release.version}")
                        .setMessage("Скачать APK из GitHub Releases? Установку обновления потребуется подтвердить в Android.")
                        .setNegativeButton("Позже", null).setPositiveButton("Скачать APK") { _, _ -> external(release.apkUrl) }.show()
                }
            }, { error ->
                if (dialog.isShowing) {
                    update.isEnabled = true; update.text = "Обновить"
                    notice(if (error is ReleaseUpdateException) error.message.orEmpty() else "Не удалось проверить обновления. Проверьте подключение и повторите.")
                }
            })
        }
    }
    private fun fail(error: Exception): String = when (error) {
        is WebSessionRequiredException -> "Сессия истекла. Откройте Аккаунты и войдите в Яндекс снова."
        is WebMailException -> error.message ?: "Веб-почта отклонила запрос"
        is MailSubmissionUncertainException -> error.message.orEmpty()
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
        demo = false; unified = false; selectedMessages.clear()
        base("login")
        val content = vertical().apply { setPadding(dp(12), dp(24), dp(12), dp(24)) }
        content.addView(label(getString(R.string.app_name), 28f, bold = true))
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
    protected open fun translateLetter(body: MailBody, source: String, target: String): MailTranslation = letterTranslator.translate(body, source, target)
    protected open fun translationLanguages(): List<TranslationLanguage> = letterTranslator.languages()
    protected open fun scheduleMailSync() = MailSyncJob.schedule(this)
    protected open fun loadLocalDraft(id: String) = storage.draft(id)
    protected open fun storeLocalDraft(id: String, draft: ComposeDraft) = storage.saveDraft(id, draft)
    protected open fun removeLocalDraft(id: String) = storage.clearDraft(id)

    private fun openAccount(connected: MailAccount) {
        account = connected; folders = emptyList(); page = MailPage(emptyList(), false)
        folder = "INBOX"; query = ""; filter = ""; demo = false; unified = false; selectedMessages.clear()
        inbox()
        try { MailSyncJob.schedule(this) }
        catch (_: IllegalStateException) { notice("Аккаунт подключён. Не удалось запланировать фоновую проверку почты; включите её в настройках позднее.") }
    }

    private fun inboxTitle(): String = if (unified) "Все входящие" else when (filter) {
        "unread" -> "Непрочитанные"; "important" -> "Важные"; "pinned" -> "Закреплённые"; "news" -> "Рассылки"; "social" -> "Социальные сети"; "attachments" -> "С вложениями"
        else -> if (folder == "INBOX") "Входящие" else folders.find { it.name == folder }?.label ?: "Входящие"
    }
    private fun inboxToolbar() {
        inboxHeader.removeAllViews()
        if (selectedMessages.isEmpty()) toolbar(inboxTitle(), actions = listOf(
            Triple("Поиск по дате", MailIcon.CALENDAR) { dateSearch() }, Triple("Поиск", MailIcon.SEARCH) { search() },
            Triple("Написать", MailIcon.COMPOSE) { if (demo) compose() else compose(loadLocalDraft(account!!.id)) }), target = inboxHeader)
        else {
            toolbar(selectedMessages.size.toString(), true, listOf(
                Triple("Удалить", MailIcon.TRASH) { moveMessages(selectedMessages.toList(), "trash") },
                Triple("Это спам", MailIcon.SPAM) { spamMessages(selectedMessages.toList()) },
                Triple("В архив", MailIcon.ARCHIVE) { moveMessages(selectedMessages.toList(), "archive") },
                Triple("Прочитано", MailIcon.UNREAD) { flagMessages(selectedMessages.toList(), MailFlag.READ, true) },
                Triple("Ещё", MailIcon.MORE) { selectionActions() }), target = inboxHeader)
            inboxHeader.getChildAt(0).setBackgroundColor(Color.rgb(27, 28, 38))
        }
    }
    private fun inbox(load: Boolean = true) {
        if (load) { selectedMessages.clear(); feed = null; pageFailed = false }
        base("inbox")
        inboxHeader = vertical(); column.addView(inboxHeader); inboxToolbar()
        status = statusLabel(if (demo) "Предпросмотр · вымышленные письма" else ""); column.addView(status)
        if (query.isNotBlank()) column.addView(button("Поиск: $query  ×") { query = ""; inbox() })
        listContent = vertical()
        listScroll = MailScrollView(this, { if (!mutating && !loadingPage) inbox() }, { loadNextPage() }).apply {
            isFillViewport = true; addView(listContent)
        }
        column.addView(listScroll, LinearLayout.LayoutParams(-1, 0, 1f))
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
        val currentAccount = account ?: run { login(); return }
        if (!load) { renderMessages(); return }
        page = MailPage(emptyList(), false)
        if (!unified && query.isBlank() && filter.isBlank()) storage.cached(currentAccount.id, folder)?.let { cached ->
            page = cached.copy(messages = cached.messages.map { it.copy(ref = it.ref.copy(accountId = currentAccount.id)) })
            renderMessages()
        }
        status.text = "Загрузка писем…"; loadingPage = true
        val target = folder; val search = query; val currentFilter = filter; val combined = unified
        val threaded = search.isBlank() && (combined || folders.firstOrNull { it.name == target }?.attributes
            ?.none { it in listOf("trash", "spam", "draft", "drafts", "outbox") } != false)
        val sources = if (combined) availableAccounts().filter { it.hasWebSession } else listOf(currentAccount)
        val nextFeed = MailFeed(sources) { owner, offset -> repository(owner).messages(if (combined) "INBOX" else target, offset, search,
            currentFilter == "unread", currentFilter == "important", currentFilter.takeIf { it == "news" || it == "social" }.orEmpty(), currentFilter == "attachments", currentFilter == "pinned", threaded) }
        feed = nextFeed
        task({ (if (combined) folders else repository(currentAccount).folders()) to nextFeed.next() }, { (items, result) ->
            folders = items; page = result; loadingPage = false; showFeedStatus(nextFeed); renderMessages()
            if (!combined && search.isBlank() && currentFilter.isBlank()) task({ storage.cache(currentAccount, target, result) }, {}, {
                status.text = "Письма загружены. Не удалось сохранить локальную копию на устройстве."
            })
        }, { error ->
            loadingPage = false; pageFailed = true; status.text = fail(error)
            if (error is WebSessionRequiredException) listContent.addView(button("Повторить вход") { login() })
            listContent.addView(button("Повторить") { inbox() })
        })
    }
    private fun showFeedStatus(source: MailFeed) {
        status.text = source.failures.joinToString("\n") { (owner, error) -> "${owner.email}: ${fail(error)}" }
    }
    private fun loadNextPage() {
        val source = feed ?: return
        if (screen != "inbox" || loadingPage || pageFailed || mutating || !page.hasMore) return
        loadingPage = true; status.text = "Загрузка…"
        task({ source.next() }, { next ->
            loadingPage = false; page = next.copy(messages = (page.messages + next.messages).distinctBy { it.ref })
            showFeedStatus(source); renderMessages()
        }, { error ->
            loadingPage = false; pageFailed = true; status.text = fail(error)
            listContent.addView(button("Повторить подгрузку") { pageFailed = false; loadNextPage() })
        })
    }
    private fun toggleSelection(ref: MailRef) {
        if (mutating) return
        if (!selectedMessages.add(ref)) selectedMessages.remove(ref)
        inboxToolbar(); renderMessages()
    }
    private fun emptyView(message: String): View = vertical().apply {
        gravity = Gravity.CENTER
        addView(ImageView(this@MainActivity).apply { setImageDrawable(MailEmptyDrawable()); contentDescription = message }, LinearLayout.LayoutParams(dp(128), dp(128)))
        addView(text(message, 14f, Color.rgb(88, 88, 94)).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(12), dp(16), 0) })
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
        val scrollY = listScroll.scrollY
        val list = listContent; list.removeAllViews()
        var lastGroup = ""
        for (message in page.messages) {
            val group = MailPresentation.group(message.date)
            if (group != lastGroup) {
                list.addView(text(group, 13f, secondary, true).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0); setBackgroundColor(Color.rgb(33, 34, 36)) }, LinearLayout.LayoutParams(-1, dp(40)))
                lastGroup = group
            }
            val line = row().apply {
                gravity = Gravity.TOP; minimumHeight = dp(84); setPadding(dp(12), dp(12), dp(12), dp(12))
                setBackgroundColor(if (message.ref in selectedMessages) Color.rgb(47, 45, 75) else if (message.important) Color.rgb(53, 40, 37) else this@MainActivity.background)
            }
            val left = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
            left.addView(if (message.ref in selectedMessages) ImageView(this).apply {
                setImageDrawable(MailIconDrawable(MailIcon.CHECK, Color.WHITE)); setPadding(dp(9), dp(9), dp(9), dp(9)); background = shape(Color.rgb(255, 151, 110), 20)
                contentDescription = "Выбрано"
            } else avatar(message), LinearLayout.LayoutParams(dp(40), dp(40)))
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
            line.setOnClickListener { if (selectedMessages.isNotEmpty()) toggleSelection(message.ref) else openMessage(message.ref) }
            line.setOnLongClickListener { toggleSelection(message.ref); true }
            val read = swipeAction(if (message.unread) "Прочитано" else "Не прочитано", MailIcon.CHECK, Color.rgb(47, 49, 77)) { flagMessages(listOf(message.ref), MailFlag.READ, message.unread) }
            val actions = row().apply {
                addView(swipeAction("Ещё", MailIcon.MORE, Color.rgb(47, 49, 77)) { messageActions(message) }, LinearLayout.LayoutParams(dp(64), -1))
                addView(swipeAction("В архив", MailIcon.ARCHIVE, Color.rgb(82, 57, 48)) { moveMessages(listOf(message.ref), "archive") }, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(3) })
            }
            list.addView(MailSwipeRow(this, line, read, actions, { selectedMessages.isEmpty() && !mutating }, { flagMessages(listOf(message.ref), MailFlag.READ, true) }))
        }
        if (page.messages.isEmpty()) list.addView(emptyView(if (query.isBlank()) "В папке нет писем" else "Ничего не найдено"), LinearLayout.LayoutParams(-1, -1))
        listScroll.post { listScroll.scrollTo(0, scrollY); listScroll.checkEnd() }
    }
    private fun swipeAction(name: String, icon: MailIcon, color: Int, click: () -> Unit) = vertical().apply {
        gravity = Gravity.CENTER; background = shape(color, 12); contentDescription = name
        addView(ImageView(this@MainActivity).apply { setImageDrawable(MailIconDrawable(icon, Color.rgb(235, 235, 238))) }, LinearLayout.LayoutParams(dp(24), dp(24)))
        addView(text(name, 12f).apply { gravity = Gravity.CENTER; setPadding(dp(4), dp(5), dp(4), 0) })
        setOnClickListener { click() }
    }

    private fun drawer() {
        val overlay = FrameLayout(this).apply { setBackgroundColor(0x99000000.toInt()); setOnClickListener { frame.removeView(this) } }
        val menu = vertical().apply { setBackgroundColor(drawerColor); isClickable = true; setPadding(0, dp(16), 0, dp(16)) }
        val own = profiles[account?.id] ?: page.messages.firstOrNull { it.senderEmail.equals(account?.email, true) }
        val header = FrameLayout(this).apply { setPadding(0, dp(6), 0, dp(4)) }
        val profile = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
        fun profileHeader(value: MailSummary) {
            profile.removeAllViews()
            profile.addView(FrameLayout(this@MainActivity).apply {
                background = shape(Color.TRANSPARENT, 38).apply { setStroke(dp(1), Color.rgb(255, 218, 63)) }; setPadding(dp(4), dp(4), dp(4), dp(4))
                addView(avatar(value, 64), FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(dp(74), dp(74)))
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
        header.addView(actionIcon("Аккаунты и добавление ящика", MailIcon.ADD) { frame.removeView(overlay); accountPicker() }.apply {
            background = shape(Color.rgb(65, 75, 97), 24)
        }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { topMargin = dp(12); rightMargin = dp(20) })
        menu.addView(header)
        fun item(title: String, icon: MailIcon, selected: Boolean = false, blue: Boolean = false, unread: Int = 0, indent: Int = 0, expand: (() -> Unit)? = null, clear: (() -> Unit)? = null, click: () -> Unit) {
            val entry = row().apply {
                minimumHeight = dp(44); setPadding(dp(10 + indent * 16), 0, dp(10), 0)
                if (selected) background = shape(Color.rgb(65, 75, 97), 24)
                setOnClickListener { frame.removeView(overlay); click() }
            }
            entry.addView(ImageView(this).apply { setImageDrawable(MailIconDrawable(icon, if (blue) Color.rgb(66, 174, 218) else Color.rgb(177, 183, 197), filled = true)) }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(14) })
            entry.addView(text(title, 16f, bold = selected), LinearLayout.LayoutParams(0, -2, 1f))
            if (unread > 0) entry.addView(text(unread.toString(), 12f, if (selected) Color.BLACK else Color.rgb(177, 183, 197)).apply {
                gravity = Gravity.CENTER; minWidth = dp(24); setPadding(dp(5), 0, dp(5), 0)
                if (selected) background = shape(Color.rgb(255, 218, 63), 12)
            }, LinearLayout.LayoutParams(-2, dp(24)))
            if (expand != null) entry.addView(actionIcon("Вложенные папки: $title", MailIcon.CHEVRON, Color.rgb(177, 183, 197), expand).apply { setPadding(dp(7), dp(7), dp(7), dp(7)) }, LinearLayout.LayoutParams(dp(32), dp(32)))
            if (clear != null) entry.addView(actionIcon("Очистить «$title»", MailIcon.BROOM, Color.rgb(177, 183, 197)) {
                frame.removeView(overlay); clear()
            }.apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }, LinearLayout.LayoutParams(dp(40), dp(40)))
            menu.addView(entry, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(8); rightMargin = dp(8) })
        }
        fun view(filterName: String) { unified = false; folder = "INBOX"; filter = filterName; query = ""; inbox() }
        if (!demo && availableAccounts().count { it.hasWebSession } > 1) {
            item("Все входящие", MailIcon.ALL_INBOXES, unified) { unified = true; folder = "INBOX"; filter = ""; query = ""; inbox() }
            menu.addView(View(this).apply { setBackgroundColor(Color.rgb(80, 87, 105)) }, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(6); bottomMargin = dp(6) })
        }
        item("Входящие", MailIcon.INBOX, !unified && folder == "INBOX" && filter.isBlank(), true, unread = folders.firstOrNull { it.name == "INBOX" }?.unread ?: 0) { view("") }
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
            val icon = when (entry.attributes.firstOrNull()) { "sent" -> MailIcon.SENT; "trash" -> MailIcon.TRASH; "spam" -> MailIcon.SPAM; "draft", "drafts" -> MailIcon.DRAFT; "archive" -> MailIcon.ARCHIVE; else -> MailIcon.FOLDER }
            val children = items.filter { it.parent == entry.name }
            val expand: (() -> Unit)? = if (children.isEmpty()) null else { {
                if (!expandedFolders.add(entry.name)) expandedFolders.remove(entry.name)
                frame.removeView(overlay); drawer()
            } }
            val clear: (() -> Unit)? = if (entry.attributes.any { it == "trash" || it == "spam" }) ({ clearFolder(entry) }) else null
            item(entry.label, icon, folder == entry.name && filter.isBlank(), unread = entry.unread, indent = indent, expand = expand, clear = clear) { unified = false; folder = entry.name; filter = ""; query = ""; inbox() }
            if (entry.name in expandedFolders) children.forEach { folderItem(it, indent + 1) }
        }
        items.filter { it.parent.isBlank() || items.none { parent -> parent.name == it.parent } }
            .sortedBy { entry -> order.indexOf(entry.attributes.firstOrNull()).let { if (it < 0) 99 else it } }
            .forEach { folderItem(it, 0) }
        menu.addView(View(this), LinearLayout.LayoutParams(-1, dp(18)))
        item("Важные", MailIcon.IMPORTANT, filter == "important") { view("important") }
        item("Закреплённые", MailIcon.PIN, filter == "pinned") { view("pinned") }
        item("Непрочитанные", MailIcon.UNREAD, filter == "unread") { view("unread") }
        menu.addView(View(this), LinearLayout.LayoutParams(-1, dp(18)))
        item("Управление рассылками", MailIcon.MAILING_MANAGE) { mailingSenders() }
        item("Настройки", MailIcon.SETTINGS) { settings() }
        item("Выход", MailIcon.LOGOUT) { confirmLogout() }
        item("О приложении", MailIcon.INFO) { about() }
        val scroll = ScrollView(this).apply { addView(menu); isVerticalScrollBarEnabled = false }
        overlay.addView(scroll, FrameLayout.LayoutParams(minOf(dp(320), (resources.displayMetrics.widthPixels * 0.78).toInt()), -1))
        frame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun mailingSenders() {
        base("mailings"); toolbar("Управление рассылками", true)
        status = statusLabel(); column.addView(status)
        val content = vertical().apply { setPadding(dp(8), dp(6), dp(8), dp(12)) }; fillScroll(content)
        fun show(catalog: MailSubscriptions) {
            for ((hidden, title) in listOf(false to "Получаете", true to "Отключённые")) {
                val items = catalog.items.filter { it.hidden == hidden }
                if (items.isEmpty()) continue
                content.addView(label(title, 14f, secondary).apply { setPadding(dp(4), dp(14), dp(4), dp(8)) })
                items.forEach { item ->
                    content.addView(row().apply {
                        background = shape(Color.rgb(35, 35, 39), 8); minimumHeight = dp(64); setPadding(dp(12), dp(10), dp(12), dp(10))
                        addView(avatar(item.portrait(), 36), LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(12) })
                        addView(vertical().apply {
                            addView(text(item.name, 14f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                            addView(text(item.email, 12f, secondary).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0) })
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        contentDescription = "Рассылка: ${item.name}"; setOnClickListener { subscriptionDetails(item, catalog) }
                    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
                }
            }
            if (catalog.items.isEmpty()) content.addView(emptyView("Рассылок пока нет"), LinearLayout.LayoutParams(-1, dp(320)))
        }
        if (demo) show(MailSubscriptions(listOf(MailSubscription("letters@example.invalid", "Новости проекта", false)), false))
        else {
            val selected = account!!; status.text = "Загрузка рассылок…"
            task({ repository(selected).subscriptions() }, { catalog -> status.text = ""; show(catalog) }, { error ->
                status.text = fail(error); content.addView(button("Повторить") { mailingSenders() })
            })
        }
    }
    private fun subscriptionDetails(item: MailSubscription, catalog: MailSubscriptions) {
        val selected = account
        base("mailing-detail"); toolbar(item.name, true)
        status = statusLabel(); column.addView(status)
        val content = vertical()
        val header = vertical().apply { setPadding(dp(20), dp(18), dp(20), dp(18)); setBackgroundColor(Color.rgb(45, 55, 70)); gravity = Gravity.CENTER_HORIZONTAL }
        header.addView(avatar(item.portrait(), 56), LinearLayout.LayoutParams(dp(56), dp(56)))
        header.addView(label(item.name, 18f, bold = true)); header.addView(text(item.email, 13f, secondary))
        header.addView(button(if (item.hidden) "Включить рассылку" else "Отключить рассылку") {
            if (demo) { notice("Изменения недоступны в предпросмотре"); return@button }
            val moveExisting = CheckBox(this).apply { text = if (item.hidden) "Вернуть существующие письма во Входящие" else "Перенести существующие письма в Удалённые"; isChecked = false; setTextColor(Color.WHITE) }
            AlertDialog.Builder(this).setTitle(if (item.hidden) "Включить рассылку?" else "Отключить рассылку?")
                .setMessage(if (item.hidden) "Новые письма будут снова поступать во Входящие." else "Новые письма этого отправителя будут автоматически попадать в Удалённые. Настройка действует в Яндекс Почте.")
                .setView(moveExisting).setNegativeButton("Отмена", null).setPositiveButton("Подтвердить") { _, _ ->
                    if (mutating) return@setPositiveButton
                    mutating = true; status.text = "Сохранение настройки…"
                    task({ repository(selected!!).setSubscription(item, !item.hidden, moveExisting.isChecked, catalog.optinEnabled) }, { refreshed ->
                        mutating = false
                        subscriptionDetails(refreshed.items.first { it.email.equals(item.email, true) }, refreshed)
                        Toast.makeText(this, "Настройка рассылки сохранена", Toast.LENGTH_SHORT).show()
                    }, { error -> mutating = false; status.text = fail(error) })
                }.show()
        }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(18) })
        content.addView(header)
        content.addView(label("Недавние письма", 13f, secondary))
        val letters = vertical(); content.addView(letters); fillScroll(content)
        fun show(result: MailPage) {
            if (result.messages.isEmpty()) letters.addView(emptyView("В папке нет писем"), LinearLayout.LayoutParams(-1, dp(260)))
            result.messages.forEach { message -> letters.addView(vertical().apply {
                setPadding(dp(16), dp(14), dp(16), dp(14)); background = shape(Color.rgb(22, 22, 24), 4)
                addView(text(message.from, 14f, bold = message.unread)); addView(text(message.subject, 14f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, dp(6)) })
                addView(text(message.snippet, 13f, secondary).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                setOnClickListener { openMessage(message.ref.copy(accountId = selected?.id.orEmpty())) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) }) }
        }
        if (demo) show(MailPage(emptyList(), false)) else task({ repository(selected!!).messages("INBOX", query = "from:\"${item.email.replace("\"", "")}\"") }, { show(it) }, { error -> status.text = fail(error) })
    }

    private fun dateSearch() {
        val now = Calendar.getInstance()
        DatePickerDialog(this, { _, year, month, day -> query = MailPresentation.dayQuery(LocalDate.of(year, month + 1, day)); inbox() }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun accountPicker() {
        if (demo) { login(); return }
        val accounts = availableAccounts()
        val names = accounts.map { it.email }.toTypedArray() + "Добавить аккаунт"
        AlertDialog.Builder(this).setTitle("Аккаунты").setItems(names) { _, position ->
            if (position == accounts.size) login() else if (!accounts[position].hasWebSession) login("Для этого аккаунта нужно войти через веб-почту") else {
                unified = false; selectedMessages.clear(); account = accounts[position]; storage.activeId = account!!.id; folder = "INBOX"; query = ""; filter = ""; folders = emptyList(); page = MailPage(emptyList(), false); inbox()
            }
        }.setNegativeButton("Закрыть", null).show()
    }
    private fun search() {
        val field = field("Тема, отправитель или текст", query)
        AlertDialog.Builder(this).setTitle("Поиск в текущей папке").setView(field).setPositiveButton("Найти") { _, _ -> query = field.text.toString().trim(); inbox() }.setNegativeButton("Отмена", null).show()
    }
    private fun openMessage(ref: MailRef) {
        if (screen != "thread" && screen != "reader") readerThread = null
        if (ref.threadId.isNotBlank() && !demo) { openThread(ref); return }
        if (!demo && folders.any { it.name == ref.folder && it.attributes.any { symbol -> symbol == "draft" || symbol == "drafts" } }) {
            val selected = owner(ref)
            task({ repository(selected).serverDraft(ref) }, { draft ->
                account = selected; storage.activeId = selected.id; storeLocalDraft(selected.id, draft); compose(draft)
            }); return
        }
        if (demo) {
            val summary = page.messages.find { it.ref == ref }!!
            reader(MailBody(summary, "Демонстрационный получатель", "", "Это вымышленное письмо. Здесь появится текст вашей почты после подключения аккаунта.", null, emptyList(), "")); return
        }
        val selected = owner(ref)
        base("loading"); toolbar("Письмо", true); column.addView(label("Загрузка письма…", color = secondary))
        task({ repository(selected).body(ref) }, { body ->
            reader(body.copy(summary = body.summary.copy(ref = body.summary.ref.copy(accountId = selected.id))))
            if (body.summary.unread) {
                task({ repository(selected).flag(ref, MailFlag.READ, true) }, {
                    readerSummary = readerSummary?.copy(unread = false)
                    readerTranslation?.let { state -> state.original = state.original.copy(summary = state.original.summary.copy(unread = false)) }
                    page = page.copy(messages = page.messages.map { if (it.ref == ref) it.copy(unread = false) else it })
                    getSystemService(NotificationManager::class.java).cancel(selected.id + ":" + ref.folder, ref.mid.hashCode())
                }, { notice("Письмо открыто, но отметку прочитанности не удалось сохранить. Обновите список позднее.") })
            }
        }, { error -> inbox(false); notice(fail(error)) })
    }
    private fun openThread(ref: MailRef) {
        readerThread = ref
        base("thread"); toolbar("Цепочка писем", true)
        status = statusLabel("Загрузка цепочки…"); column.addView(status)
        val content = vertical(); var offset = 0; var more = true; var busy = false
        val known = mutableSetOf<MailRef>()
        lateinit var scroll: MailScrollView
        fun load() {
            if (busy || !more) return
            busy = true
            task({ repository(owner(ref)).thread(ref, offset) }, { result ->
                val added = result.messages.filter { known.add(it.ref) }
                busy = false; more = result.hasMore && result.nextOffset > offset && added.isNotEmpty(); offset = result.nextOffset; status.text = ""
                added.forEach { message ->
                    content.addView(vertical().apply {
                        setPadding(dp(12), dp(12), dp(12), dp(12)); background = shape(Color.rgb(31, 31, 34), 8)
                        addView(text(message.from, 16f, bold = message.unread)); addView(label(message.subject, 15f)); addView(text(MailPresentation.date(message.date), 12f, secondary))
                        addView(label(message.snippet, 14f, secondary)); contentDescription = "Открыть письмо цепочки"; tag = message.ref
                        setOnClickListener { openMessage(message.ref) }
                    }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(6), dp(3), dp(6), dp(3)) })
                }
                if (known.isEmpty()) content.addView(label("В цепочке нет доступных писем"))
                scroll.post { scroll.checkEnd() }
            }, { error -> busy = false; status.text = fail(error); content.addView(button("Повторить загрузку цепочки") { openThread(ref) }) })
        }
        scroll = MailScrollView(this, { openThread(ref) }, { load() }).apply { addView(content); isFillViewport = true }
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); load()
    }
    private fun reader(body: MailBody) {
        renderReader(ReaderTranslationState(body, storage.externalImages))
    }
    private fun renderReader(state: ReaderTranslationState) {
        base("reader")
        readerTranslation = state
        val body = if (state.showTranslated) state.result?.body ?: state.original else state.original
        readerSummary = state.original.summary
        var imageAction: ImageButton? = null
        var reloadImages: (() -> Unit)? = null
        val imageTitle = if (state.externalImages.get()) "Отключить внешние изображения" else "Загрузить изображения"
        val headerActions = mutableListOf<Triple<String, MailIcon, () -> Unit>>()
        if (body.html != null) headerActions.add(Triple(imageTitle, MailIcon.IMAGE) {
            state.externalImages.set(!state.externalImages.get())
            storage.externalImages = state.externalImages.get()
            imageAction?.contentDescription = if (state.externalImages.get()) "Отключить внешние изображения" else "Загрузить изображения"
            imageAction?.setImageDrawable(MailIconDrawable(MailIcon.IMAGE, if (state.externalImages.get()) secondary else Color.rgb(235, 87, 87)))
            reloadImages?.invoke()
        })
        headerActions.add(Triple("Перевести письмо", MailIcon.TRANSLATE) { if (!demo) translationOptions(state) })
        headerActions.add(Triple("Действия", MailIcon.MORE) { if (!demo) messageActions(readerSummary ?: state.original.summary) })
        toolbar(if (state.showTranslated) "Перевод" else "Письмо", true, headerActions)
        val header = column.getChildAt(0) as LinearLayout
        imageAction = (0 until header.childCount).map { header.getChildAt(it) }.filterIsInstance<ImageButton>().find { it.contentDescription == imageTitle }
        imageAction?.setImageDrawable(MailIconDrawable(MailIcon.IMAGE, if (state.externalImages.get()) secondary else Color.rgb(235, 87, 87)))
        status = statusLabel(); column.addView(status)
        val content = vertical()
        content.addView(label(body.summary.subject, 23f, bold = true))
        content.addView(label(body.summary.from, 18f, bold = true))
        if (body.summary.senderEmail.isNotBlank()) content.addView(label(body.summary.senderEmail, 13f, secondary))
        content.addView(label("Кому: ${body.to}" + if (body.cc.isNotBlank()) "\nКопия: ${body.cc}" else "", 13f, secondary))
        content.addView(label(DateFormat.format("d MMMM yyyy, HH:mm", body.summary.date).toString(), 13f, secondary))
        if (body.html != null) {
            val view = MailBodyWebView(this)
            web = view
            val imagesEnabled = state.externalImages
            view.setBackgroundColor(Color.WHITE)
            view.settings.apply {
                javaScriptEnabled = false; allowFileAccess = false; allowContentAccess = false
                blockNetworkLoads = !imagesEnabled.get(); domStorageEnabled = false
                useWideViewPort = true; loadWithOverviewMode = true
                builtInZoomControls = true; displayZoomControls = false
            }
            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { view.requestLayout() }
                override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) { view.requestLayout() }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                    if (request.url.scheme == "data") return null
                    return if (imagesEnabled.get() && !request.isForMainFrame && request.method == "GET") MailHtml.image(request.url.toString()) else MailHtml.blocked()
                }
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    if (request.hasGesture() && url.scheme in listOf("https", "http", "mailto")) {
                        AlertDialog.Builder(this@MainActivity).setMessage("Открыть ссылку во внешнем приложении?\n${url.host ?: "Почтовый адрес"}")
                            .setPositiveButton("Открыть") { _, _ -> external(url.toString()) }.setNegativeButton("Отмена", null).show()
                    }
                    return true
                }
            }
            val document = MailHtml.document(body.html)
            fun load() = view.loadDataWithBaseURL(null, document, "text/html", "UTF-8", null)
            reloadImages = {
                view.settings.blockNetworkLoads = !imagesEnabled.get()
                load()
            }
            load()
            content.addView(view, LinearLayout.LayoutParams(-1, -2))
        } else content.addView(label(body.text.ifBlank { "Письмо не содержит текста" }).apply { setTextIsSelectable(true) })
        body.attachments.forEach { attachment -> content.addView(button("↓  ${attachment.name}") { download(body.summary.ref, attachment) }) }
        // The extra space lets the last line or attachment scroll above the floating actions.
        content.setPadding(0, 0, 0, dp(100))
        val readerArea = FrameLayout(this)
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(content); contentDescription = "Содержимое письма" }
        readerArea.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val actions = row().apply {
            contentDescription = "Действия с письмом"
            background = shape(Color.argb(200, 36, 36, 39), 30)
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        listOf(Triple("Ответить", MailIcon.REPLY) { prepareReply(state.original, false) },
            Triple("Ответить всем", MailIcon.REPLY_ALL) { prepareReply(state.original, true) },
            Triple("Переслать", MailIcon.FORWARD) { forward(state.original) }).forEach { (title, icon, action) ->
            actions.addView(actionIcon(title, icon, action = action).apply {
                alpha = 0.9f; tooltipText = title; setPadding(dp(21), dp(13), dp(21), dp(13))
            }, LinearLayout.LayoutParams(dp(64), dp(48)))
        }
        readerArea.addView(actions, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })
        column.addView(readerArea, LinearLayout.LayoutParams(-1, 0, 1f))
    }
    private fun translationOptions(state: ReaderTranslationState) {
        if (state.busy) return
        if (state.languages.isNotEmpty()) { showTranslationDialog(state); return }
        state.busy = true
        status.text = "Загрузка языков перевода…"
        task({ translationLanguages() }, { languages ->
            state.busy = false; state.languages = languages; state.target = if (languages.any { it.code == "ru" }) "ru" else languages.first().code
            status.text = ""; showTranslationDialog(state)
        }, { _ ->
            state.busy = false; state.languages = listOf(TranslationLanguage("en", "Английский"), TranslationLanguage("ru", "Русский"))
            state.error = "Полный список языков недоступен. Можно перевести на русский или английский."
            status.text = ""; showTranslationDialog(state)
        })
    }
    private fun showTranslationDialog(state: ReaderTranslationState) {
        translationDialog?.dismiss()
        val content = vertical().apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val choices = row().apply { gravity = Gravity.TOP }
        fun languageName(code: String) = if (code == "auto") "Авто" else state.languages.find { it.code == code }?.name ?: code.uppercase(java.util.Locale.ROOT)
        var from: Button? = null; var to: Button? = null
        lateinit var dialog: AlertDialog
        fun chooseLanguage(source: Boolean) {
            val languages = (if (source) listOf(TranslationLanguage("auto", "Определить автоматически")) else emptyList()) + state.languages
            AlertDialog.Builder(this).setTitle(if (source) "Язык письма" else "Язык перевода").setItems(languages.map { it.name }.toTypedArray()) { _, index ->
                if (source) state.source = languages[index].code else state.target = languages[index].code
                from?.text = getString(R.string.translation_language_choice, languageName(state.source))
                to?.text = getString(R.string.translation_language_choice, languageName(state.target))
            }.setNegativeButton("Отмена", null).show()
        }
        val result = state.result
        fun languageField(title: String, code: String, source: Boolean): LinearLayout = vertical().apply {
            addView(text(title, 11f, secondary).apply { maxLines = 1 })
            val value = if (result == null) button(getString(R.string.translation_language_choice, languageName(code))) { chooseLanguage(source) }.apply {
                contentDescription = if (source) "Язык письма" else "Язык перевода"
                background = shape(Color.rgb(39, 39, 43), 10); textSize = 14f; gravity = Gravity.CENTER
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                if (source) from = this else to = this
            } else text(languageName(code), 15f).apply { gravity = Gravity.CENTER; background = shape(Color.rgb(39, 39, 43), 10); maxLines = 2 }
            addView(value, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(6) })
        }
        val source = result?.source ?: state.source; val target = result?.target ?: state.target
        choices.contentDescription = "Направление перевода: ${languageName(source)} → ${languageName(target)}"
        choices.addView(languageField("Язык оригинала", source, true), LinearLayout.LayoutParams(0, -2, 1f))
        choices.addView(text("→", 24f, secondary).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(36), dp(48)).apply { topMargin = dp(20) })
        choices.addView(languageField("Язык перевода", target, false), LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(choices)
        val action = if (result != null) button(if (state.showTranslated) "Показать оригинал" else "Показать перевод") {
            dialog.dismiss(); state.showTranslated = !state.showTranslated; state.error = ""; renderReader(state)
        } else button("Перевести") {
            dialog.dismiss(); state.busy = true; state.error = ""; status.text = "Перевод…"
            task({ translateLetter(state.original, state.source, state.target) }, { translated ->
                state.busy = false; state.result = translated; state.showTranslated = true; renderReader(state)
            }, { error ->
                state.busy = false; status.text = ""
                state.error = if (error is MailTranslationException) error.message.orEmpty() else "Не удалось получить перевод. Проверьте соединение и повторите."
                showTranslationDialog(state)
            })
        }
        action.background = shape(Color.rgb(255, 218, 63), 10); action.setTextColor(Color.rgb(24, 24, 27))
        content.addView(action, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(16) })
        if (state.error.isNotBlank()) content.addView(label(state.error, 13f, secondary).apply { setPadding(0, dp(12), 0, 0) })
        if (result == null) content.addView(label("Текст переводит Яндекс. Оригинал письма сохранён.", 12f, secondary).apply { setPadding(0, dp(12), 0, 0) })
        dialog = AlertDialog.Builder(this).setTitle("Перевод письма").setView(content).setNegativeButton("Закрыть", null).create()
        translationDialog = dialog; dialog.show()
    }
    private fun translateMessage(summary: MailSummary) {
        if (summary.ref.threadId.isNotBlank()) { openThread(summary.ref); return }
        val state = readerTranslation
        if (screen == "reader" && state?.original?.summary?.ref == summary.ref) translationOptions(state)
        else withBody(summary) { body -> reader(body); readerTranslation?.let { translationOptions(it) } }
    }

    private fun prepareReply(body: MailBody, all: Boolean) {
        if (demo) { compose(ComposeDraft(subject = "Re: ${body.summary.subject}")); return }
        val selected = owner(body.summary.ref)
        account = selected; storage.activeId = selected.id
        task({
            val raw = repository(selected).replyAddresses(body.summary.ref, all)
            ComposeDraft(to = raw.first, cc = raw.second, subject = if (body.summary.subject.startsWith("Re:", true)) body.summary.subject else "Re: ${body.summary.subject}",
                body = "\n\n${body.text.lines().joinToString("\n") { "> $it" }}", replyId = body.messageId)
        }, { compose(it) })
    }

    private fun owner(ref: MailRef): MailAccount = (if (ref.accountId.isBlank()) account else availableAccounts().find { it.id == ref.accountId })
        ?: throw IllegalStateException("Аккаунт письма недоступен")
    private data class MessageChanges(val completed: List<MailRef>, val errors: List<String>)
    private fun changeMessages(refs: List<MailRef>, work: (MailRepository, List<MailRef>) -> Unit, update: (MailSummary) -> MailSummary?) {
        if (mutating || refs.isEmpty()) return
        if (demo) { notice("Изменения недоступны в предпросмотре"); return }
        val groups = refs.groupBy { owner(it) }
        mutating = true; status.text = "Выполняется…"
        task({
            val completed = mutableListOf<MailRef>(); val errors = mutableListOf<String>()
            for ((owner, items) in groups) {
                try { work(repository(owner), items); completed.addAll(items) }
                catch (error: Exception) { errors.add("${owner.email}: ${fail(error)}") }
            }
            MessageChanges(completed, errors)
        }, { result ->
            mutating = false
            val removed = page.messages.filter { it.ref in result.completed && update(it) == null }.map { it.ref }
            feed?.removed(removed)
            page = page.copy(messages = page.messages.mapNotNull { if (it.ref in result.completed) update(it) else it })
            selectedMessages.removeAll(result.completed.toSet())
            if (screen == "inbox") { inboxToolbar(); renderMessages() } else if (result.completed.isNotEmpty()) inbox(false)
            status.text = result.errors.joinToString("\n")
        }, { error -> mutating = false; status.text = fail(error) })
    }
    private fun flagMessages(refs: List<MailRef>, flag: MailFlag, value: Boolean) = changeMessages(refs,
        { repository, items -> repository.flag(items, flag, value) }, {
            if ((flag == MailFlag.READ && filter == "unread" && value) || (flag == MailFlag.IMPORTANT && filter == "important" && !value)) null
            else if (flag == MailFlag.READ) it.copy(unread = !value) else it.copy(important = value)
        })
    private fun moveMessages(refs: List<MailRef>, symbol: String) = changeMessages(refs, { repository, items -> repository.moveTo(items, symbol) }, { null })
    private fun spamMessages(refs: List<MailRef>) = changeMessages(refs, { repository, items -> repository.spam(items) }, { null })
    private fun chooseFolder(refs: List<MailRef>) {
        if (demo || refs.isEmpty()) return
        val owners = refs.map { owner(it) }.distinctBy { it.id }
        if (owners.size > 1) { notice("Для переноса в пользовательскую папку выберите письма одного аккаунта"); return }
        task({ repository(owners.single()).folders() }, { targets ->
            AlertDialog.Builder(this).setTitle("В папку").setItems(targets.map { it.label }.toTypedArray()) { _, index ->
                changeMessages(refs, { repository, items -> repository.move(items, targets[index].name) }, { null })
            }.setNegativeButton("Отмена", null).show()
        })
    }
    private fun chooseLabel(refs: List<MailRef>) {
        if (demo || refs.isEmpty()) return
        val owners = refs.map { owner(it) }.distinctBy { it.id }
        if (owners.size > 1) { notice("Для метки выберите письма одного аккаунта"); return }
        task({ repository(owners.single()).labels() }, { labels ->
            if (labels.isEmpty()) { notice("В аккаунте пока нет пользовательских меток"); return@task }
            AlertDialog.Builder(this).setTitle("Метка").setItems(labels.map { it.name }.toTypedArray()) { _, index ->
                changeMessages(refs, { repository, items -> repository.applyLabel(items, labels[index].id) }, { it })
            }.setNegativeButton("Отмена", null).show()
        })
    }
    private fun pinMessage(summary: MailSummary) {
        val selected = owner(summary.ref)
        task({ repository(selected).pinned(summary.ref) }, { pinned ->
            AlertDialog.Builder(this).setTitle(if (pinned) "Открепить письмо?" else "Закрепить письмо?")
                .setMessage("Изменение сохранится в Яндекс Почте.")
                .setNegativeButton("Отмена", null).setPositiveButton(if (pinned) "Открепить" else "Закрепить") { _, _ ->
                    changeMessages(listOf(summary.ref), { repo, refs -> repo.pin(refs, !pinned) }, { it })
                }.show()
        })
    }
    private fun clearFolder(target: MailFolder) {
        if (demo || unified || mutating) return
        val selected = account ?: return
        AlertDialog.Builder(this).setTitle("Очистить «${target.label}»?")
            .setMessage("Все письма в этой папке будут безвозвратно удалены на сервере. Отменить очистку нельзя.")
            .setNegativeButton("Отмена", null).setPositiveButton("Очистить") { _, _ ->
                mutating = true
                task({ repository(selected).clearFolder(target.name) }, { folder = target.name; filter = ""; query = ""; inbox() }, { error -> mutating = false; notice(fail(error)) })
            }.show()
    }
    private fun actionSheet(actions: List<Triple<String, MailIcon, () -> Unit>>) {
        val dialog = android.app.Dialog(this)
        val content = vertical().apply { background = shape(Color.rgb(31, 31, 34), 18); setPadding(dp(8), dp(10), dp(8), dp(12)) }
        content.addView(View(this).apply { background = shape(Color.rgb(72, 72, 78), 2) }, LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(10) })
        actions.forEach { (name, icon, action) -> content.addView(row().apply {
            minimumHeight = dp(46); setPadding(dp(12), 0, dp(12), 0)
            addView(ImageView(this@MainActivity).apply { setImageDrawable(MailIconDrawable(icon, Color.rgb(226, 226, 230))) }, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(text(name, 14f).apply { setPadding(dp(16), 0, 0, 0) }); contentDescription = name
            setOnClickListener { dialog.dismiss(); action() }
        }) }
        dialog.setContentView(ScrollView(this).apply { addView(content); isFillViewport = true })
        dialog.window?.apply { setBackgroundDrawableResource(android.R.color.transparent); setGravity(Gravity.BOTTOM); setLayout(-1, -2) }
        dialog.show(); dialog.window?.setLayout(-1, -2)
    }
    private fun selectionActions() {
        val refs = selectedMessages.toList()
        actionSheet(listOf(
            Triple("Выбрать все загруженные", MailIcon.CHECK) { selectedMessages.addAll(page.messages.map { it.ref }); inboxToolbar(); renderMessages() },
            Triple("Не прочитано", MailIcon.UNREAD) { flagMessages(refs, MailFlag.READ, false) },
            Triple("Важное", MailIcon.IMPORTANT) { flagMessages(refs, MailFlag.IMPORTANT, true) },
            Triple("Убрать из важных", MailIcon.IMPORTANT) { flagMessages(refs, MailFlag.IMPORTANT, false) },
            Triple("Закрепить", MailIcon.PIN) { changeMessages(refs, { repository, items -> repository.pin(items, true) }, { it }) },
            Triple("Открепить", MailIcon.PIN) { changeMessages(refs, { repository, items -> repository.pin(items, false) }, { if (filter == "pinned") null else it }) },
            Triple("В папку", MailIcon.FOLDER) { chooseFolder(refs) }, Triple("Метка", MailIcon.TAG) { chooseLabel(refs) }))
    }
    private fun withBody(summary: MailSummary, action: (MailBody) -> Unit) {
        if (demo) { notice("Это вымышленное письмо"); return }
        val selected = owner(summary.ref)
        task({ repository(selected).body(summary.ref) }, { body -> action(body.copy(summary = body.summary.copy(ref = summary.ref))) })
    }
    private fun forward(body: MailBody) {
        if (!demo) { account = owner(body.summary.ref); storage.activeId = account!!.id }
        compose(ComposeDraft(subject = "Fwd: ${body.summary.subject}", body = "\n\n— Пересылаемое письмо —\n${body.text}"))
    }
    private fun printMessage(body: MailBody) {
        val document = WebView(this)
        document.settings.apply { javaScriptEnabled = false; allowFileAccess = false; allowContentAccess = false; blockNetworkLoads = true }
        web?.destroy(); web = document
        document.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                val manager = getSystemService(android.print.PrintManager::class.java)
                manager.print(body.summary.subject, view.createPrintDocumentAdapter("Письмо"), null)
            }
        }
        document.loadDataWithBaseURL(null, "<h2>${WebMailData.html(body.summary.subject)}</h2>" + WebMailData.html(body.summary.from) + WebMailData.html(body.text), "text/html", "UTF-8", null)
    }
    private fun messageActions(summary: MailSummary) {
        val refs = listOf(summary.ref)
        actionSheet(listOf(
            Triple("Ответить", MailIcon.REPLY) { withBody(summary) { prepareReply(it, false) } },
            Triple("Переслать", MailIcon.FORWARD) { withBody(summary) { forward(it) } },
            Triple("Удалить", MailIcon.TRASH) { moveMessages(refs, "trash") },
            Triple("В архив", MailIcon.ARCHIVE) { moveMessages(refs, "archive") },
            Triple(if (summary.unread) "Прочитано" else "Не прочитано", MailIcon.UNREAD) { flagMessages(refs, MailFlag.READ, summary.unread) },
            Triple(if (summary.important) "Убрать из важных" else "Важное", MailIcon.IMPORTANT) { flagMessages(refs, MailFlag.IMPORTANT, !summary.important) },
            Triple("В папку", MailIcon.FOLDER) { chooseFolder(refs) }, Triple("Метка", MailIcon.TAG) { chooseLabel(refs) },
            Triple("Закрепление", MailIcon.PIN) { pinMessage(summary) },
            Triple("Перевести", MailIcon.TRANSLATE) { translateMessage(summary) },
            Triple("Это спам", MailIcon.SPAM) { spamMessages(refs) },
            Triple("Распечатать", MailIcon.PRINT) { withBody(summary) { printMessage(it) } }))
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
        val submissionStarted = java.util.concurrent.atomic.AtomicBoolean(draft.uncertain)
        editor = { draft.copy(to = to.text.toString(), cc = cc.text.toString(), bcc = bcc.text.toString(), subject = subject.text.toString(), body = bodyInput.text.toString(), uncertain = uncertain || submissionStarted.get(), signature = signature.text.toString()) }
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
                .setMessage(if (uncertain) "Предыдущий запрос мог дойти до сервера. Проверьте Отправленные перед повтором, чтобы не создать дубликат." else "Кому: ${current.to}\n${current.subject.ifBlank { "Без темы" }}" + if (current.sendAt > 0) "\nОтправить: ${DateFormat.format("d MMM yyyy, HH:mm", current.sendAt)}" else "")
                .setNegativeButton("Отмена", null).setPositiveButton("Отправить") { _, _ ->
                    sending = true; saveEditor(); setEditorBusy(true)
                    status.text = "Отправка… Не закрывайте экран."
                    task({ repository(selected).send(current, current.signature.orEmpty()) {
                        submissionStarted.set(true)
                        storeLocalDraft(selected.id, current.copy(uncertain = true))
                    } }, {
                        sending = false; editor = null; editorAccount = null
                        removeLocalDraft(selected.id); Toast.makeText(this, if (current.sendAt > 0) "Отложенная отправка сохранена в Яндекс Почте" else "Письмо принято веб-почтой", Toast.LENGTH_LONG).show(); inbox()
                    }, { error ->
                        sending = false; setEditorBusy(false); uncertain = error is MailSubmissionUncertainException; submissionStarted.set(uncertain); saveEditor()
                        status.text = if (uncertain) "Результат не подтверждён. Проверьте Отправленные перед повторной отправкой." else "Письмо не отправлено. Черновик сохранён на устройстве."
                        notice(fail(error))
                    })
                }.show()
        }
        val bar = row()
        bar.addView(actionIcon("Закрыть письмо", MailIcon.CLOSE) { goBack() })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(actionIcon("Время отправки и напоминание", MailIcon.REMINDER) { if (!sending) composeTiming() })
        bar.addView(actionIcon("Прикрепить файл", MailIcon.ATTACHMENT) {
            if (demo || sending) return@actionIcon
            saveEditor()
            pickAttachments.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            })
        })
        bar.addView(actionIcon("Параметры письма", MailIcon.MORE) {
            AlertDialog.Builder(this).setItems(arrayOf("Копия и скрытая копия", "Сохранить подпись", "Сохранить в Черновики", "Выбрать контакт")) { _, index ->
                if (index == 0) { (cc.parent as View).visibility = View.VISIBLE; (bcc.parent as View).visibility = View.VISIBLE }
                else if (index == 1 && !demo) { storage.setSignature(account!!.id, signature.text.toString()); Toast.makeText(this, "Подпись сохранена", Toast.LENGTH_SHORT).show() }
                else if (index == 2) saveEditorToServer(false)
                else if (index == 3) chooseContact()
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
        if (draft.sendAt > 0) content.addView(label("Отправить: ${DateFormat.format("d MMM yyyy, HH:mm", draft.sendAt)}", 13f).apply { setOnClickListener { composeTiming() } })
        if (draft.replyReminderAt > 0) content.addView(label("Напомнить об ответе: ${DateFormat.format("d MMM yyyy, HH:mm", draft.replyReminderAt)}", 13f).apply { setOnClickListener { composeTiming() } })
        if (draft.deliveryReport) content.addView(label("Запрошен отчёт о доставке", 13f, secondary))
        if (draft.originalHtml != null) content.addView(label("Текстовый режим: изменение текста заменит исходное оформление письма.", 12f, secondary))
        bodyInput.setPadding(dp(16), dp(12), dp(16), dp(12)); bodyInput.minLines = 1; bodyInput.minimumHeight = dp(42)
        content.addView(bodyInput)
        draft.attachments.forEachIndexed { index, attachment ->
            content.addView(row().apply {
                addView(label("${attachment.name} · ${attachment.size / 1024} КБ", 13f), LinearLayout.LayoutParams(0, -2, 1f))
                addView(actionIcon("Удалить вложение ${attachment.name}", MailIcon.CLOSE) {
                    if (!sending) editor?.invoke()?.let { current ->
                        val next = current.copy(attachments = current.attachments.filterIndexed { position, _ -> position != index })
                        account?.let { storeLocalDraft(it.id, next) }; compose(next)
                    }
                })
            })
        }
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

    private fun saveEditorToServer(close: Boolean) {
        if (demo || sending) return
        val current = editor?.invoke() ?: return
        val selected = account ?: return
        if (!current.hasContent) { removeLocalDraft(selected.id); if (close) inbox(); return }
        saveEditor(); sending = true; setEditorBusy(true); status.text = "Сохранение в Черновики…"
        task({ repository(selected).saveServerDraft(current, current.signature.orEmpty()).also { storeLocalDraft(selected.id, it) } }, { saved ->
            sending = false; editor = null; editorAccount = null
            if (close) { removeLocalDraft(selected.id); inbox() } else compose(saved)
            Toast.makeText(this, "Сохранено в папке «Черновики» Яндекс Почты", Toast.LENGTH_SHORT).show()
        }, { error ->
            sending = false; setEditorBusy(false); status.text = "Сохранение на сервере не подтверждено. Локальная копия сохранена."
            notice(fail(error))
        })
    }
    private fun composeTiming() {
        val current = editor?.invoke() ?: return
        fun apply(next: ComposeDraft) {
            if (!demo) account?.let { storeLocalDraft(it.id, next) }
            compose(next)
        }
        fun pick(title: String, previous: Long, picked: (Long) -> Unit) {
            val date = Calendar.getInstance().apply { timeInMillis = maxOf(previous, System.currentTimeMillis() + 60 * 60 * 1000) }
            DatePickerDialog(this, { _, year, month, day ->
                TimePickerDialog(this, { _, hour, minute ->
                    date.set(year, month, day, hour, minute, 0); date.set(Calendar.MILLISECOND, 0)
                    if (date.timeInMillis <= System.currentTimeMillis()) notice("Выберите будущее время") else picked(date.timeInMillis)
                }, date.get(Calendar.HOUR_OF_DAY), date.get(Calendar.MINUTE), true).apply { setTitle(title) }.show()
            }, date.get(Calendar.YEAR), date.get(Calendar.MONTH), date.get(Calendar.DAY_OF_MONTH)).apply {
                setTitle(title); datePicker.minDate = System.currentTimeMillis(); datePicker.maxDate = System.currentTimeMillis() + 365L * 24 * 60 * 60 * 1000
            }.show()
        }
        AlertDialog.Builder(this).setTitle("Отправка и уведомления").setItems(arrayOf(
            "Отправить позже", "Напомнить, если не будет ответа", if (current.deliveryReport) "Не запрашивать отчёт о доставке" else "Сообщить о доставке", "Сбросить время и уведомления")) { _, index ->
            when (index) {
                0 -> pick("Когда отправить письмо", current.sendAt) { apply(current.copy(sendAt = it)) }
                1 -> pick("Когда напомнить об ответе", current.replyReminderAt) { apply(current.copy(replyReminderAt = it)) }
                2 -> apply(current.copy(deliveryReport = !current.deliveryReport))
                3 -> apply(current.copy(sendAt = 0, replyReminderAt = 0, deliveryReport = false))
            }
        }.setNegativeButton("Закрыть", null).show()
    }
    private fun chooseContact() {
        if (demo || sending) return
        val selected = account ?: return
        val current = editor?.invoke() ?: return
        val search = field("Имя или адрес контакта")
        val message = label("Загрузка контактов…", 13f, secondary)
        val results = ListView(this).apply { minimumHeight = dp(180) }
        val content = vertical().apply { addView(search); addView(message); addView(results, LinearLayout.LayoutParams(-1, dp(220))) }
        val dialog = AlertDialog.Builder(this).setTitle("Контакты Яндекс Почты").setView(content).setNegativeButton("Закрыть", null).create()
        var revision = 0
        fun lookup() {
            val request = ++revision; val query = search.text.toString().trim()
            if (query.length > 200) { message.text = "Введите более короткий запрос"; return }
            task({ repository(selected).suggestContacts(query) }, { contacts ->
                if (!dialog.isShowing || request != revision) return@task
                message.text = if (contacts.isEmpty()) "Контакты не найдены" else ""
                results.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, contacts)
                results.setOnItemClickListener { _, _, position, _ ->
                    val next = current.copy(to = listOf(current.to.trim().trimEnd(','), contacts[position]).filter { it.isNotBlank() }.joinToString(", "))
                    storeLocalDraft(selected.id, next); dialog.dismiss(); compose(next)
                }
            }, { error -> if (dialog.isShowing && request == revision) message.text = fail(error) })
        }
        val delayed = Runnable { lookup() }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                revision++; search.removeCallbacks(delayed); search.postDelayed(delayed, 350)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        dialog.setOnDismissListener { revision++; search.removeCallbacks(delayed) }
        dialog.show(); lookup()
    }
    private fun setEditorBusy(busy: Boolean) {
        fun update(view: View) {
            if (view is EditText || view is Button || view is ImageButton) view.isEnabled = !busy
            if (view is android.view.ViewGroup) for (index in 0 until view.childCount) update(view.getChildAt(index))
        }
        update(column)
    }

    private fun settings() {
        base("settings"); toolbar("Настройки", true)
        val content = vertical().apply { setPadding(dp(16), dp(8), dp(16), dp(24)) }
        fun heading(title: String) = content.addView(text(title, 20f, bold = true).apply { setPadding(0, dp(12), 0, dp(8)) })
        fun action(title: String, click: () -> Unit) = content.addView(button(title, click).apply { background = shape(Color.rgb(36, 36, 39), 12) },
            LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(6); bottomMargin = dp(6) })
        heading("Уведомления")
        val health = label("", 13f, secondary).apply { background = shape(Color.rgb(29, 29, 32), 12); setPadding(dp(12), dp(12), dp(12), dp(12)) }
        fun updateHealth() {
            val lines = mutableListOf<String>()
            lines.add(if (!storage.notifications) "Фоновая проверка выключена" else if (MailSyncJob.isScheduled(this)) "Фоновая задача запланирована" else "Фоновая задача отсутствует. Нажмите «Проверить почту сейчас».")
            if (!MailSyncJob.notificationsAvailable(this)) lines.add("Android заблокировал показ уведомлений приложения или канал «Новые письма».")
            if (getSystemService(android.os.PowerManager::class.java).isPowerSaveMode)
                lines.add("Включено энергосбережение. Android может блокировать сеть и откладывать проверку почты в фоне.")
            if (Build.VERSION.SDK_INT >= 28 && getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted)
                lines.add("Android ограничивает работу Я.Почты в фоне. Разрешите её в настройках приложения.")
            storage.lastSync?.let { last ->
                lines.add("Последняя проверка: ${DateFormat.format("dd.MM HH:mm", last.at)}. Ящиков: ${last.checked}, новых писем: ${last.found}, уведомлений: ${last.posted}.")
                if (last.baselines > 0) lines.add("Первичная проверка: существующие письма запомнены без уведомлений.")
                last.problems.forEach { problem -> lines.add(when (problem) {
                    SyncProblem.PERMISSION -> "Письма найдены, но показ уведомлений запрещён. Они не помечены обработанными."
                    SyncProblem.SESSION -> "Сессия одного из ящиков истекла. Повторите вход в этот аккаунт."
                    SyncProblem.NETWORK -> "Не удалось подключиться к почте. Проверка будет повторена."
                    SyncProblem.STORAGE -> "Защищённое хранилище недоступно. Разблокируйте устройство и откройте приложение."
                    SyncProblem.RESPONSE -> "Не удалось разобрать ответ веб-почты. Проверка будет повторена."
                }) }
            } ?: lines.add("Фоновая проверка ещё не выполнялась")
            health.text = lines.joinToString("\n")
        }
        refreshSyncStatus = { updateHealth() }
        val toggle = CheckBox(this).apply {
            text = "Проверять новую почту в фоне"; setTextColor(Color.WHITE); setPadding(dp(16), dp(12), dp(16), dp(12)); isChecked = storage.notifications
            setOnCheckedChangeListener { _, checked ->
                if (demo) { if (checked) { isChecked = false; notice("Сначала подключите почту") }; return@setOnCheckedChangeListener }
                if (checked && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    isChecked = false; permissions.launch(Manifest.permission.POST_NOTIFICATIONS); return@setOnCheckedChangeListener
                }
                storage.notifications = checked; MailSyncJob.schedule(this@MainActivity)
                updateHealth()
            }
        }
        content.addView(toggle)
        content.addView(label("Периодическая проверка примерно раз в 15 минут. Android может задерживать её при энергосбережении. Мгновенная доставка ещё не подключена.", 14f, secondary))
        content.addView(health, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(10) }); updateHealth()
        action("Проверить почту сейчас") check@{
            if (demo || !storage.notifications) { notice("Сначала подключите почту и включите фоновую проверку"); return@check }
            MailSyncJob.schedule(this); health.text = "Проверка почты…"
            task({ MailSync.check(this) }, { updateHealth() }, { health.text = fail(it) })
        }
        action("Тестовое уведомление") {
            if (!MailSyncJob.testNotification(this)) notice("Разрешите уведомления приложения и канал «Новые письма» в настройках Android")
        }
        action("Настройки уведомлений Android") {
            startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
        }
        action("Работа приложения в фоне") {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        heading("Аккаунты и письма")
        action("Аккаунты") { accountPicker() }
        action("Подписи в Яндекс Почте") { serverSignatures() }
        content.addView(label("Редактор сохраняет локальную копию. «Сохранить в Черновики» отправляет черновик с вложениями в Яндекс Почту. Настройки рассылок и закрепления также сохраняются на сервере.", 14f, secondary))
        if (!demo) action("Выйти из аккаунта на этом устройстве") { confirmLogout() }
        fillScroll(content)
    }
    private fun serverSignatures() {
        if (demo) { notice("Сначала подключите почту"); return }
        val selected = account ?: return
        base("signatures"); toolbar("Подписи", true); status = statusLabel("Загрузка подписей…"); column.addView(status)
        val content = vertical(); fillScroll(content)
        fun edit(item: MailSignature?) {
            val plain = item?.let { android.text.Html.fromHtml(it.html, android.text.Html.FROM_HTML_MODE_LEGACY).toString() }.orEmpty()
            val input = field("Текст подписи", plain, true)
            val dialog = AlertDialog.Builder(this).setTitle(if (item == null) "Новая подпись" else "Подпись")
                .setView(input).setNegativeButton("Отмена", null).setPositiveButton("Сохранить на сервере") { _, _ ->
                    task({ repository(selected).saveSignature(item?.id, input.text.toString(), item?.html) }, { serverSignatures() })
                }
            if (item != null) dialog.setNeutralButton("Удалить") { _, _ ->
                AlertDialog.Builder(this).setMessage("Удалить эту подпись из Яндекс Почты?").setNegativeButton("Отмена", null).setPositiveButton("Удалить") { _, _ ->
                    task({ repository(selected).saveSignature(item.id, null, item.html) }, { serverSignatures() })
                }.show()
            }
            dialog.show()
        }
        task({ repository(selected).serverSignatures() }, { signatures ->
            status.text = ""
            content.addView(label("Подписи хранятся на сервере Яндекс Почты.", 13f, secondary))
            signatures.forEachIndexed { index, item ->
                val plain = android.text.Html.fromHtml(item.html, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                content.addView(label("Подпись ${index + 1}" + if (item.isDefault) " · по умолчанию" else "", 16f, bold = true))
                content.addView(label(plain.ifBlank { "Пустая подпись" }, 14f, secondary))
                content.addView(button("Изменить подпись ${index + 1}") { edit(item) })
                content.addView(button("Использовать в приложении") { storage.setSignature(selected.id, plain); Toast.makeText(this, "Подпись выбрана для редактора", Toast.LENGTH_SHORT).show() })
            }
            content.addView(button("Добавить подпись") { edit(null) })
        }, { error -> status.text = fail(error) })
    }
    private fun confirmLogout() {
        if (demo) { login(); return }
            AlertDialog.Builder(this).setMessage("Удалить с этого устройства аккаунт, его кэш и локальный черновик? Письма на сервере останутся.")
                .setPositiveButton("Выйти") { _, _ ->
                    val selected = account!!; storage.removeAccount(selected.id)
                    getSystemService(NotificationManager::class.java).activeNotifications.filter { it.tag?.startsWith(selected.id) == true }
                        .forEach { getSystemService(NotificationManager::class.java).cancel(it.tag, it.id) }
                    account = storage.accounts().firstOrNull(); unified = false; filter = ""; query = ""; selectedMessages.clear(); folders = emptyList(); page = MailPage(emptyList(), false)
                    MailSyncJob.schedule(this); if (account?.hasWebSession != true) login() else { folder = "INBOX"; inbox() }
                }.setNegativeButton("Отмена", null).show()
    }

    private fun download(ref: MailRef, attachment: MailAttachment) {
        if (demo) return
        val selected = owner(ref)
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
        if (screen == "inbox" && selectedMessages.isNotEmpty()) { if (!mutating) { selectedMessages.clear(); inboxToolbar(); renderMessages() }; return }
        if (screen == "mailing-detail") { mailingSenders(); return }
        if (screen == "compose") {
            if (demo) { inbox(); return }
            if (editor?.invoke()?.hasContent != true) {
                account?.let { removeLocalDraft(it.id) }; inbox(); return
            }
            AlertDialog.Builder(this).setTitle("Сохранить черновик?")
                .setPositiveButton("В Яндекс Почту") { _, _ -> saveEditorToServer(true) }
                .setNeutralButton("Только на устройстве") { _, _ -> saveEditor(); inbox() }.setNegativeButton("Продолжить", null).show(); return
        }
        if (screen == "reader" && readerThread != null) { openThread(readerThread!!); return }
        if (screen == "thread") { readerThread = null; inbox(); return }
        if (screen == "signatures") { settings(); return }
        if (screen in listOf("reader", "settings", "loading", "mailings")) { inbox(); return }
        if (screen == "login" && account?.hasWebSession == true) { inbox(); return }
        moveTaskToBack(true)
    }
}
