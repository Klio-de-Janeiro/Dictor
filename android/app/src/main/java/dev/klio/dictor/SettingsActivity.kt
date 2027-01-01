package dev.klio.dictor

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.InputType
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Observer
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.klio.dictor.DictorColors.accent as ACCENT
import dev.klio.dictor.DictorColors.background as BG
import dev.klio.dictor.DictorColors.blue as BLUE
import dev.klio.dictor.DictorColors.border as BORDER
import dev.klio.dictor.DictorColors.inset as INSET
import dev.klio.dictor.DictorColors.panel as PANEL
import dev.klio.dictor.DictorColors.selected as SELECTED
import dev.klio.dictor.DictorColors.text as TEXT
import java.util.concurrent.Executors

class SettingsActivity : Activity() {
    private lateinit var preferences: Preferences
    private lateinit var exportPreferences: ExportPreferences
    private val work by lazy { WorkManager.getInstance(this) }
    private val exportWork by lazy { work.getWorkInfosByTagLiveData(AutoExport.TAG) }
    private val exportObserver = Observer<List<WorkInfo>> { updateExportStatus(it) }
    private val exportStatuses = mutableMapOf<ExportRoute, TextView>()
    private val exportButtons = mutableMapOf<ExportRoute, Button>()
    private lateinit var library: LinearLayout
    private lateinit var settings: ScrollView
    private lateinit var list: ListView
    private lateinit var folder: TextView
    private lateinit var activeFolder: TextView
    private lateinit var fileMessage: TextView
    private lateinit var settingsMessage: TextView
    private lateinit var play: Button
    private lateinit var stop: Button
    private lateinit var export: Button
    private lateinit var selectAll: Button
    private lateinit var transcript: Button
    private lateinit var libraryTab: Button
    private lateinit var settingsTab: Button
    private lateinit var voiceInputs: List<EditText>
    private var records = emptyList<RecordingStore.Clip>()
    private val selectedUris = mutableSetOf<Uri>()
    private val selected get() = selectedUris.singleOrNull()?.let { uri -> records.firstOrNull { it.uri == uri } }
    private var alternateTab = false
    private var audio: MediaPlayer? = null
    private var pendingCopies = emptyList<RecordingStore.Clip>()
    private var exportTextName: String? = null
    private var exporting = false
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = Preferences(this)
        exportPreferences = ExportPreferences(this)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        selectedUris.addAll(savedInstanceState?.getStringArrayList("selected").orEmpty().map(Uri::parse))
        pendingCopies = savedInstanceState?.getStringArrayList("copyUris").orEmpty().zip(
            savedInstanceState?.getStringArrayList("copyNames").orEmpty()
        ).map { (uri, name) -> RecordingStore.Clip(Uri.parse(uri), name, 0) }
        exportTextName = savedInstanceState?.getString("exportTextName")

        val root = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(BG)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 35) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    view.setPadding(bars.left + dp(16), bars.top + dp(12), bars.right + dp(16), bars.bottom + dp(12))
                }
                insets
            }
        }
        setContentView(root)
        val page = column()
        root.addView(page, LinearLayout.LayoutParams(
            if (resources.configuration.screenWidthDp > 760) dp(700) else -1, -1))
        page.addView(button("‹  Dictor") { finish() },
            LinearLayout.LayoutParams(-2, dp(54)).apply { bottomMargin = dp(10) })
        val tabs = LinearLayout(this).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = surface(INSET, 9)
        }
        libraryTab = weightedButton(tabs, "Записи") { showTab(false) }
        settingsTab = weightedButton(tabs, "Настройки") { showTab(true) }
        page.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        library = createLibrary()
        settings = createSettings()
        page.addView(library, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(settings, LinearLayout.LayoutParams(-1, 0, 1f))
        showFolder()
        showTab(savedInstanceState?.getBoolean("settings") ?: false)
    }

    private fun createLibrary() = column().apply {
        activeFolder = label("", 14)
        addView(activeFolder)
        val selectionActions = LinearLayout(this@SettingsActivity)
        selectAll = weightedButton(selectionActions, "Выбрать все", ::toggleAll)
        weightedButton(selectionActions, "Обновить", ::refresh)
        addView(selectionActions, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        list = ListView(this@SettingsActivity).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            background = surface(INSET, 8, BORDER)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setOnItemClickListener { _, _, position, _ ->
                val uri = records[position].uri
                if (isItemChecked(position)) selectedUris.add(uri) else selectedUris.remove(uri)
                fileMessage.text = ""
                updateButtons()
            }
        }
        addView(list, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(8) })
        val actions = LinearLayout(this@SettingsActivity)
        play = weightedButton(actions, "Слушать", ::playRecording)
        stop = weightedButton(actions, "Стоп", ::stopPlayback)
        transcript = weightedButton(actions, "Текст", ::showTranscript)
        addView(actions, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        export = button("Экспорт WAV", ::chooseExport).apply { tintSurface(BLUE, 8, ACCENT) }
        addView(export, LinearLayout.LayoutParams(-1, -2))
        fileMessage = label("", 14).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        addView(fileMessage)
        updateButtons()
    }

    private fun createSettings() = ScrollView(this).apply {
        addView(column().apply {
            addView(label("Автоэкспорт WAV", 19, true))
            addView(label("Отправляет новые WAV после сохранения. Без сети файлы ждут отправки.", 14))
            for (route in ExportRoute.entries) {
                val configure = button(route.title) { configureExport(route) }
                exportButtons[route] = configure
                addView(configure, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
                val status = label("", 14).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
                exportStatuses[route] = status
                addView(status)
            }
            updateExportStatus(emptyList())
            addView(label("Папка сохранения", 19, true))
            folder = label("", 16)
            addView(folder)
            addView(button("Выбрать папку", ::chooseFolder))
            addView(button("Вернуть Music/Dictor") {
                preferences.choose(null)
                showFolder()
                settingsMessage.text = "Новые записи будут сохраняться в Music/Dictor."
            })

            addView(label("Silero VAD", 19, true))
            val fields = listOf(
                "Порог речи · 0,10–0,95",
                "Пауза до закрытия · 0,2–30 с",
                "Буфер начала · 0–2000 мс",
                "Минимум речи · 32–1000 мс",
            )
            voiceInputs = fields.mapIndexed { index, text ->
                addView(label(text, 14))
                EditText(this@SettingsActivity).apply {
                    contentDescription = text
                    setSingleLine()
                    inputType = InputType.TYPE_CLASS_NUMBER or
                        (if (index < 2) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
                    setTextColor(TEXT)
                    addView(this, LinearLayout.LayoutParams(-1, dp(45)))
                }
            }
            fillFields(preferences.voice())
            addView(button("Сохранить Silero", ::saveVoice))
            addView(button("По умолчанию") { fillFields(VoiceSettings()) })
            settingsMessage = label("Действует со следующего запуска записи.", 14)
            addView(settingsMessage)
        })
    }

    private fun showFolder() {
        folder.text = preferences.destinationLabel
        activeFolder.text = "Папка сохранения\n${preferences.destinationLabel}"
    }

    private fun showTab(showSettings: Boolean) {
        alternateTab = showSettings
        library.visibility = if (showSettings) View.GONE else View.VISIBLE
        settings.visibility = if (showSettings) View.VISIBLE else View.GONE
        libraryTab.tintSurface(if (showSettings) INSET else SELECTED, 6)
        settingsTab.tintSurface(if (showSettings) SELECTED else INSET, 6)
        if (!showSettings) refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("settings", alternateTab)
        outState.putStringArrayList("selected", ArrayList(selectedUris.map(Uri::toString)))
        outState.putStringArrayList("copyUris", ArrayList(pendingCopies.map { it.uri.toString() }))
        outState.putStringArrayList("copyNames", ArrayList(pendingCopies.map { it.name }))
        outState.putString("exportTextName", exportTextName)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        exportWork.observeForever(exportObserver)
    }

    override fun onStop() {
        exportWork.removeObserver(exportObserver)
        stopPlayback()
        super.onStop()
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    private fun refresh() = io.execute {
        val result = RecordingStore.library(applicationContext)
        runOnUiThread {
            if (!isDestroyed) {
                records = result.clips
                selectedUris.retainAll(records.map { it.uri }.toSet())
                list.clearChoices()
                list.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_multiple_choice,
                    records.map { it.name }) {
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                        (super.getView(position, convertView, parent) as CheckedTextView).apply {
                            checkMarkTintList = ColorStateList.valueOf(ACCENT)
                            if (convertView == null) {
                                background = StateListDrawable().apply {
                                    addState(intArrayOf(android.R.attr.state_checked), surface(SELECTED, 5))
                                    addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
                                }
                            }
                            setTextColor(TEXT)
                            textSize = 14f
                            minHeight = dp(50)
                            maxLines = 2
                            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                        }
                }
                applyChecks()
                fileMessage.text = when {
                    result.unavailableFolders -> "Одна из папок недоступна. Выберите её снова для доступа."
                    records.isEmpty() -> "Сохранённых записей пока нет."
                    else -> ""
                }
                updateButtons()
            }
        }
    }

    private fun applyChecks() {
        records.forEachIndexed { index, clip -> list.setItemChecked(index, clip.uri in selectedUris) }
        for (index in 0 until list.childCount) {
            (list.getChildAt(index) as? CheckedTextView)?.isChecked = list.isItemChecked(list.firstVisiblePosition + index)
        }
    }

    private fun toggleAll() {
        if (selectedUris.size == records.size) selectedUris.clear()
        else selectedUris.addAll(records.map { it.uri })
        applyChecks()
        fileMessage.text = ""
        updateButtons()
    }

    private fun updateButtons() {
        selectAll.isEnabled = records.isNotEmpty()
        selectAll.text = if (records.isNotEmpty() && selectedUris.size == records.size) "Снять выбор" else "Выбрать все"
        play.isEnabled = selected != null
        stop.isEnabled = audio != null
        val count = selectedUris.size
        export.text = if (count > 0) "Экспорт WAV ($count)" else "Экспорт WAV"
        export.isEnabled = count > 0 && !exporting
        transcript.isEnabled = selected?.let { transcriptFile(this, it.name).isFile } == true && !exporting
    }

    private fun updateExportStatus(jobs: List<WorkInfo>) {
        for (route in ExportRoute.entries) {
            val revision = exportPreferences.revision(route)
            exportButtons[route]?.text = route.title
            val related = jobs.filter { revision in it.tags }
            val pending = related.count { !it.state.isFinished }
            val failures = related.filter { it.state == WorkInfo.State.FAILED }
            val sent = related.count { it.state == WorkInfo.State.SUCCEEDED }
            exportStatuses[route]?.text = when {
                revision == null -> "Выключено"
                else -> buildList {
                    if (pending > 0) add("В очереди $pending")
                    if (sent > 0) add("Отправлено $sent")
                    if (failures.isNotEmpty()) {
                        add("Ошибок ${failures.size}. ${failures.last().outputData.getString(AutoExport.ERROR).orEmpty()}")
                    }
                    if (isEmpty()) add("Ждёт новых записей")
                }.joinToString("\n")
            }
        }
    }

    private fun configureExport(route: ExportRoute) {
        val revision = exportPreferences.revision(route)
        val saved = revision?.let { runCatching { exportPreferences.fields(route, it) }.getOrNull() }
        val fieldNames = when (route) {
            ExportRoute.TELEGRAM -> listOf("Токен бота", "Chat ID или @имя канала")
            ExportRoute.EMAIL -> listOf("Сервер SMTP", "Порт TLS", "Адрес отправителя",
                "Пароль приложения", "Адрес получателя")
        }
        val placeholders = when (route) {
            ExportRoute.TELEGRAM -> listOf("", "")
            ExportRoute.EMAIL -> listOf("smtp.gmail.com", "465 или 587", "you@example.com", "", "archive@example.com")
        }
        val fields = mutableListOf<EditText>()
        val content = ScrollView(this).apply {
            addView(column().apply {
                setPadding(dp(18), 0, dp(18), dp(10))
                isFocusableInTouchMode = true
                val info = when (route) {
                    ExportRoute.TELEGRAM -> "Создайте бота в @BotFather и нажмите Start в чате с ним. В группе или канале добавьте бота и отправьте туда сообщение."
                    ExportRoute.EMAIL -> "Используйте SMTP и пароль приложения вашего почтового сервиса. На каждую запись придёт письмо с WAV."
                }
                addView(label(info, 14))
                fieldNames.forEachIndexed { index, title ->
                    val secret = route == ExportRoute.TELEGRAM && index == 0 || route == ExportRoute.EMAIL && index == 3
                    val field = EditText(this@SettingsActivity).apply {
                        id = View.generateViewId()
                        inputType = when {
                            secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                            route == ExportRoute.EMAIL && index == 1 -> InputType.TYPE_CLASS_NUMBER
                            route == ExportRoute.EMAIL && index in listOf(2, 4) ->
                                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        }
                        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                        setSingleLine()
                        setText(saved?.getOrNull(index) ?: if (route == ExportRoute.EMAIL && index == 1) "465" else "")
                        hint = placeholders[index]
                        setTextColor(TEXT)
                    }
                    addView(label(title, 14).apply { labelFor = field.id })
                    addView(field, LinearLayout.LayoutParams(-1, dp(48)))
                    fields.add(field)
                }
            })
        }
        val form = content.getChildAt(0) as LinearLayout
        val message = label("", 14).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (route == ExportRoute.TELEGRAM) "Отправка в Telegram" else "Отправка на почту")
            .setView(content)
            .setNegativeButton("Отмена", null)
            .setPositiveButton(if (revision == null) "Включить" else "Сохранить", null)
        if (revision != null) builder.setNeutralButton("Выключить", null)
        val dialog = builder.create()
        fun change(values: List<String>?) {
            try {
                values?.let { ExportTransport.validate(route, it) }
                if (values != saved || values == null) {
                    exportPreferences.save(route, values)
                    if (revision != null) work.cancelAllWorkByTag(revision)
                }
                updateExportStatus(exportWork.value.orEmpty())
                dialog.dismiss()
            } catch (error: IllegalArgumentException) {
                message.text = error.message
                content.post { content.fullScroll(View.FOCUS_DOWN) }
            } catch (_: Exception) {
                message.text = "Не удалось сохранить настройки автоэкспорта"
                content.post { content.fullScroll(View.FOCUS_DOWN) }
            }
        }
        if (route == ExportRoute.TELEGRAM) {
            form.addView(button("Найти чат") { findTelegramChat(dialog, fields[0], fields[1], message) })
        }
        form.addView(message)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            change(fields.map { it.text.toString().trim() })
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { change(null) }
    }

    private fun findTelegramChat(dialog: AlertDialog, tokenField: EditText, chatField: EditText, message: TextView) {
        val token = tokenField.text.toString().trim()
        message.text = "Ищу чаты…"
        io.execute {
            val result = runCatching { ExportTransport.telegramChats(token) }
            runOnUiThread {
                if (isDestroyed || !dialog.isShowing || token != tokenField.text.toString().trim()) return@runOnUiThread
                result.onSuccess { chats ->
                    if (chats.isEmpty()) {
                        message.text = "Чаты не найдены. Нажмите Start или напишите боту, затем повторите поиск."
                    } else {
                        message.text = ""
                        AlertDialog.Builder(this).setTitle("Куда отправлять WAV?")
                            .setItems(chats.map { "${it.title} (${it.id})" }.toTypedArray()) { _, index ->
                                chatField.setText(chats[index].id)
                            }
                            .setNegativeButton("Отмена", null)
                            .show()
                    }
                }.onFailure { error ->
                    message.text = when (error) {
                        is IllegalArgumentException, is DeliveryRejected -> error.message
                        else -> "Не удалось подключиться к Telegram"
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun showTranscript() {
        val name = selected?.name ?: return
        val file = transcriptFile(this, name)
        val text = runCatching { file.readText() }.getOrElse {
            fileMessage.text = "Не удалось открыть TXT. " + it.message.orEmpty()
            return
        }
        val content = ScrollView(this).apply {
            addView(label(text.ifBlank { "Речь не распознана." }, 16).apply {
                setTextColor(TEXT)
                setBackgroundColor(PANEL)
                setTextIsSelectable(true)
                setPadding(dp(18), dp(12), dp(18), dp(12))
            })
        }
        AlertDialog.Builder(this).setTitle("Расшифровка").setView(content)
            .setNegativeButton("Закрыть", null)
            .setPositiveButton("Экспорт TXT") { _, _ ->
                exportTextName = name
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, file.name), EXPORT_TEXT)
            }.show()
    }

    private fun playRecording() {
        val clip = selected ?: return
        stopPlayback()
        val player = MediaPlayer()
        audio = player
        try {
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            player.setDataSource(this, clip.uri)
            player.setOnPreparedListener {
                if (audio === it) {
                    it.start()
                    fileMessage.text = "Идёт воспроизведение\n${clip.name}"
                }
            }
            player.setOnCompletionListener { if (audio === it) stopPlayback() }
            player.setOnErrorListener { source, _, _ ->
                if (audio === source) {
                    stopPlayback()
                    fileMessage.text = "Не удалось воспроизвести WAV."
                }
                true
            }
            player.prepareAsync()
            updateButtons()
        } catch (error: Exception) {
            stopPlayback()
            fileMessage.text = "Не удалось воспроизвести WAV. ${error.message.orEmpty()}"
        }
    }

    private fun stopPlayback() {
        audio?.release()
        audio = null
        updateButtons()
    }

    @Suppress("DEPRECATION")
    private fun chooseFolder() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(ACCESS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        preferences.destination?.let { picker.putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
        startActivityForResult(picker, PICK_FOLDER)
    }

    private fun chooseExport() {
        val clips = records.filter { it.uri in selectedUris }
        if (clips.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Экспорт WAV (${clips.size})")
            .setItems(arrayOf("Поделиться", "Сохранить в папку")) { _, choice ->
                if (choice == 0) share(clips) else pickCopyFolder(clips)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun share(clips: List<RecordingStore.Clip>) {
        val uris = ArrayList(clips.map { it.uri })
        val clip = ClipData("Dictor WAV", arrayOf("audio/wav"), ClipData.Item(uris.first()))
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        intent.type = "audio/wav"
        intent.clipData = clip
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(intent, "Поделиться WAV")) }
            .onFailure { fileMessage.text = "Не удалось открыть меню отправки." }
    }

    @Suppress("DEPRECATION")
    private fun pickCopyFolder(clips: List<RecordingStore.Clip>) {
        pendingCopies = clips
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(ACCESS), EXPORT_FOLDER)
    }

    @Deprecated("Native Activity result for system document pickers")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = if (resultCode == RESULT_OK) data?.data else null
        when (requestCode) {
            PICK_FOLDER -> if (uri != null && data != null) saveFolder(uri, data.flags)
            EXPORT_FOLDER -> {
                val clips = pendingCopies
                pendingCopies = emptyList()
                if (clips.isNotEmpty() && uri != null) exportFile("WAV") {
                    val saved = RecordingStore.copyToFolder(applicationContext, clips, uri)
                    "Сохранено WAV $saved из ${clips.size}."
                }
            }
            EXPORT_TEXT -> {
                val name = exportTextName
                exportTextName = null
                if (name != null && uri != null) exportFile("TXT") {
                    val output = checkNotNull(contentResolver.openOutputStream(uri, "wt"))
                    output.use { stream -> transcriptFile(applicationContext, name).inputStream().use { it.copyTo(stream) } }
                    "TXT экспортирован."
                }
            }
        }
    }

    private fun saveFolder(uri: Uri, flags: Int) {
        runCatching {
            check(flags and ACCESS == ACCESS) { "Нужно разрешение на чтение и запись в папке" }
            val default = uri.authority == "com.android.externalstorage.documents" &&
                DocumentsContract.getTreeDocumentId(uri).equals("primary:Music/Dictor", true)
            if (default) {
                preferences.choose(null)
            } else {
                contentResolver.takePersistableUriPermission(uri, ACCESS)
                val name = runCatching { RecordingStore.directoryLabel(this, uri) }
                    .getOrElse { DocumentsContract.getTreeDocumentId(uri) }
                preferences.choose(uri, name)
            }
            showFolder()
            settingsMessage.text = "Папка сохранена. Действует со следующей записи."
        }.onFailure { settingsMessage.text = it.message ?: "Не удалось сохранить папку" }
    }

    private fun exportFile(kind: String, copy: () -> String) {
        exporting = true
        updateButtons()
        fileMessage.text = "Экспортирую $kind…"
        io.execute {
            val result = runCatching(copy)
            runOnUiThread {
                if (!isDestroyed) {
                    exporting = false
                    updateButtons()
                    fileMessage.text = result.getOrElse { "Ошибка экспорта. ${it.message.orEmpty()}" }
                }
            }
        }
    }

    private fun fillFields(value: VoiceSettings) {
        val values = listOf(value.threshold, value.pauseSeconds, value.bufferMs, value.speechMs)
        voiceInputs.zip(values).forEach { (field, number) ->
            field.setText(number.toString().removeSuffix(".0").replace('.', ','))
        }
    }

    private fun saveVoice() {
        val raw = voiceInputs.map { it.text.toString().trim().replace(',', '.') }
        runCatching {
            val settings = VoiceSettings(raw[0].toFloat(), raw[1].toFloat(), raw[2].toInt(), raw[3].toInt())
            preferences.save(settings)
            settingsMessage.text = "Silero сохранён. Изменения действуют со следующей записи."
        }.onFailure { error ->
            settingsMessage.text = if (error is NumberFormatException) "Проверьте числовые значения."
            else error.message ?: "Не удалось сохранить Silero"
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(TEXT)
        setPadding(dp(4), dp(7), dp(4), dp(7))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(title: String, click: () -> Unit) = Button(this).apply {
        text = title
        textSize = 14f
        isAllCaps = false
        minHeight = dp(54)
        stateListAnimator = null
        setPadding(dp(9), 0, dp(9), 0)
        tintSurface(PANEL, 7, BORDER)
        setOnClickListener { click() }
    }

    private fun weightedButton(row: LinearLayout, title: String, click: () -> Unit) =
        button(title, click).also {
            row.addView(it, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                if (row.childCount > 0) marginStart = dp(4)
            })
        }

    companion object {
        private const val PICK_FOLDER = 201
        private const val EXPORT_FOLDER = 202
        private const val EXPORT_TEXT = 203
        private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
