package dev.klio.dictor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import dev.klio.dictor.DictorColors.background as BG
import dev.klio.dictor.DictorColors.border as BORDER
import dev.klio.dictor.DictorColors.inset as INSET
import dev.klio.dictor.DictorColors.panel as PANEL
import dev.klio.dictor.DictorColors.selected as SELECTED
import dev.klio.dictor.DictorColors.text as TEXT
import java.util.concurrent.Executors

class SettingsActivity : Activity() {
    private lateinit var preferences: Preferences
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
    private lateinit var transcript: Button
    private lateinit var libraryTab: Button
    private lateinit var settingsTab: Button
    private lateinit var voiceInputs: List<EditText>
    private var records = emptyList<RecordingStore.Clip>()
    private var selected: RecordingStore.Clip? = null
    private var alternateTab = false
    private var audio: MediaPlayer? = null
    private var exportSource: Uri? = null
    private var exportTextName: String? = null
    private var exporting = false
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = Preferences(this)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        exportSource = savedInstanceState?.getString("exportSource")?.let(Uri::parse)
        exportTextName = savedInstanceState?.getString("exportTextName")

        val page = column().apply {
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
        setContentView(page)
        page.addView(button("‹  Dictor") { finish() },
            LinearLayout.LayoutParams(-2, dp(48)).apply { bottomMargin = dp(10) })
        val tabs = LinearLayout(this).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = surface(INSET, 9)
        }
        libraryTab = weightedButton(tabs, "Записи") { showTab(false) }
        settingsTab = weightedButton(tabs, "Папка и Silero") { showTab(true) }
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
        list = ListView(this@SettingsActivity).apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE
            background = surface(INSET, 8, BORDER)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setOnItemClickListener { _, _, position, _ ->
                selected = records.getOrNull(position)
                fileMessage.text = selected?.name.orEmpty()
                updateButtons()
            }
        }
        addView(list, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(8) })
        val actions = LinearLayout(this@SettingsActivity)
        play = weightedButton(actions, "Слушать", ::playRecording)
        stop = weightedButton(actions, "Стоп", ::stopPlayback)
        export = weightedButton(actions, "Экспорт WAV", ::chooseExport)
        addView(actions, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })
        val libraryActions = LinearLayout(this@SettingsActivity)
        transcript = weightedButton(libraryActions, "Текст", ::showTranscript)
        weightedButton(libraryActions, "Обновить", ::refresh)
        addView(libraryActions)
        fileMessage = label("", 14).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        addView(fileMessage)
        updateButtons()
    }

    private fun createSettings() = ScrollView(this).apply {
        addView(column().apply {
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
        outState.putString("exportSource", exportSource?.toString())
        outState.putString("exportTextName", exportTextName)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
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
                val old = selected?.uri
                records = result.clips
                selected = records.firstOrNull { it.uri == old }
                list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_activated_1, records.map { it.name })
                selected?.let { list.setItemChecked(records.indexOf(it), true) }
                fileMessage.text = when {
                    result.unavailableFolders -> "Одна из папок недоступна. Выберите её снова для доступа."
                    records.isEmpty() -> "Сохранённых записей пока нет."
                    else -> "Выберите запись для прослушивания или экспорта."
                }
                updateButtons()
            }
        }
    }

    private fun updateButtons() {
        play.isEnabled = selected != null
        stop.isEnabled = audio != null
        export.isEnabled = selected != null && !exporting
        transcript.isEnabled = selected?.let { transcriptFile(this, it.name).isFile } == true && !exporting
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

    @Suppress("DEPRECATION")
    private fun chooseExport() {
        val clip = selected ?: return
        exportSource = clip.uri
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("audio/wav").putExtra(Intent.EXTRA_TITLE, clip.name), EXPORT_FILE)
    }

    @Deprecated("Native Activity result for system document pickers")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = if (resultCode == RESULT_OK) data?.data else null
        when (requestCode) {
            PICK_FOLDER -> if (uri != null && data != null) saveFolder(uri, data.flags)
            EXPORT_FILE -> {
                val source = exportSource
                exportSource = null
                if (source != null && uri != null) exportFile("WAV") {
                    RecordingStore.export(applicationContext, source, uri)
                }
            }
            EXPORT_TEXT -> {
                val name = exportTextName
                exportTextName = null
                if (name != null && uri != null) exportFile("TXT") {
                    val output = checkNotNull(contentResolver.openOutputStream(uri, "wt"))
                    output.use { stream -> transcriptFile(applicationContext, name).inputStream().use { it.copyTo(stream) } }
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

    private fun exportFile(kind: String, copy: () -> Unit) {
        exporting = true
        updateButtons()
        fileMessage.text = "Экспортирую $kind…"
        io.execute {
            val result = runCatching(copy)
            runOnUiThread {
                if (!isDestroyed) {
                    exporting = false
                    updateButtons()
                    fileMessage.text = result.fold({ "$kind экспортирован." }, { "Ошибка экспорта. ${it.message.orEmpty()}" })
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
        minHeight = dp(48)
        stateListAnimator = null
        setPadding(dp(9), 0, dp(9), 0)
        tintSurface(PANEL, 7, BORDER)
        setOnClickListener { click() }
    }

    private fun weightedButton(row: LinearLayout, title: String, click: () -> Unit) =
        button(title, click).also {
            row.addView(it, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                if (row.childCount > 0) marginStart = dp(4)
            })
        }

    companion object {
        private const val PICK_FOLDER = 201
        private const val EXPORT_FILE = 202
        private const val EXPORT_TEXT = 203
        private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
