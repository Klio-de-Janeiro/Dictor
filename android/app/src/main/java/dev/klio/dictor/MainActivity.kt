package dev.klio.dictor

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import dev.klio.dictor.DictorColors.accent as ACCENT
import dev.klio.dictor.DictorColors.background as BG
import dev.klio.dictor.DictorColors.blue as BLUE
import dev.klio.dictor.DictorColors.border as BORDER
import dev.klio.dictor.DictorColors.draft as DRAFT
import dev.klio.dictor.DictorColors.error as ERROR
import dev.klio.dictor.DictorColors.inset as INSET
import dev.klio.dictor.DictorColors.muted as MUTED
import dev.klio.dictor.DictorColors.panel as PANEL
import dev.klio.dictor.DictorColors.selected as SELECTED
import dev.klio.dictor.DictorColors.selectedBorder as SELECTED_BORDER
import dev.klio.dictor.DictorColors.stop as STOP
import dev.klio.dictor.DictorColors.text as TEXT
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var manual: Button
    private lateinit var voice: Button
    private lateinit var action: Button
    private lateinit var timer: TextView
    private lateinit var status: TextView
    private lateinit var language: Spinner
    private lateinit var caption: TextView
    private lateinit var history: TextView
    private lateinit var transcriptScroll: ScrollView
    private lateinit var copyText: Button
    private lateinit var saveText: Button
    private var shown = TranscriptSnapshot()
    private var previousFeed: TranscriptFeed? = null
    private var pendingExport: String? = null
    private var selectedVoice = false
    private var startingAt = 0L
    private var localError: String? = null

    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 120)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedVoice = savedInstanceState?.getBoolean("voice") ?: RecordingService.state.voice
        pendingExport = savedInstanceState?.getString("pendingExport")
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            setBackgroundColor(BG)
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(BG)
            if (Build.VERSION.SDK_INT >= 35) {
                setOnApplyWindowInsetsListener { view, insets ->
                    val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                    insets
                }
            }
            addView(page)
        })

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_launcher)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(7) })
            addView(label("Dictor", 25, TEXT, true).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Записи и настройки", 14) {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }.apply {
                setPadding(dp(10), 0, dp(10), 0)
                tintSurface(BG, 8, BORDER)
            }, LinearLayout.LayoutParams(-2, dp(54)))
        }
        page.addView(header, centered(440, -2))

        val controls = card(PANEL, BORDER).apply { gravity = Gravity.CENTER_HORIZONTAL }
        val modes = LinearLayout(this).apply {
            gravity = Gravity.CENTER
        }
        manual = button("Вручную", 16) { select(false) }
        voice = button("По голосу", 16) { select(true) }
        for (mode in listOf(manual, voice)) {
            mode.setPadding(dp(7), 0, dp(7), 0)
            modes.addView(mode, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
        }
        controls.addView(modes, menuWidth(284, -2))
        timer = label("00:00", 46, TEXT).apply {
            typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        }
        controls.addView(timer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        status = label("Готов", 14, MUTED).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        controls.addView(status, LinearLayout.LayoutParams(-1, -2))
        action = button("●  Запись", 24, ::toggle)
        controls.addView(action, menuWidth(244, dp(68)).apply { topMargin = dp(10) })
        page.addView(controls, centered(440, -2, 10))

        val transcriptCard = card(INSET, BORDER)
        val recognition = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        recognition.addView(label("Расшифровка", 17, TEXT, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, -2, 1f))
        language = Spinner(this).apply {
            contentDescription = "Язык TinyASR"
            adapter = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_item,
                transcriptionLanguages.keys.toList()) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    (super.getView(position, convertView, parent) as TextView).apply {
                        setTextColor(TEXT)
                        textSize = 15f
                    }
            }.also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(savedInstanceState?.getInt("language") ?: 0)
            backgroundTintList = ColorStateList.valueOf(ACCENT)
        }
        recognition.addView(language, LinearLayout.LayoutParams(-2, dp(52)))
        transcriptCard.addView(recognition, LinearLayout.LayoutParams(-1, -2))
        transcriptCard.addView(View(this).apply { setBackgroundColor(BORDER) },
            LinearLayout.LayoutParams(-1, dp(1)))
        history = label("", 16, TEXT).apply {
            gravity = Gravity.START
            setTextIsSelectable(true)
            setPadding(dp(4), dp(8), dp(4), dp(6))
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        transcriptScroll = object : ScrollView(this) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> parent.requestDisallowInterceptTouchEvent(
                        canScrollVertically(-1) || canScrollVertically(1))
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            isFillViewport = true
            addView(history)
        }
        caption = label("", 14, MUTED).apply {
            gravity = Gravity.START
            minLines = 2
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(7), dp(5), dp(7), dp(5))
            background = surface(DRAFT, 5)
        }
        val transcript = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(transcriptScroll, LinearLayout.LayoutParams(-1, dp(112)))
            addView(caption)
        }
        transcriptCard.addView(transcript, LinearLayout.LayoutParams(-1, -2))
        val textActions = LinearLayout(this)
        copyText = button("Копировать", 15, ::copyTranscript)
        saveText = button("Сохранить TXT", 15, ::saveTranscript)
        copyText.tintSurface(PANEL, 8, BORDER)
        saveText.tintSurface(PANEL, 8, BORDER)
        textActions.addView(copyText, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(8) })
        textActions.addView(saveText, LinearLayout.LayoutParams(0, -1, 1f))
        transcriptCard.addView(textActions, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(8) })
        page.addView(transcriptCard, centered(440, -2, 10))

        RecordingStore.recoverInBackground(applicationContext) { error ->
            runOnUiThread {
                if (RecordingService.state.phase == RecordingService.Phase.READY) {
                    localError = "Ошибка восстановления\n${error.message}"
                    render()
                }
            }
        }
        render()
    }

    override fun onStart() {
        super.onStart()
        handler.post(refresh)
    }

    override fun onStop() {
        handler.removeCallbacks(refresh)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("voice", selectedVoice)
        outState.putInt("language", language.selectedItemPosition)
        outState.putString("pendingExport", pendingExport)
        super.onSaveInstanceState(outState)
    }

    private fun renderTranscript() {
        val feed = RecordingService.transcriptFeed
        val snapshot = feed.snapshot
        if (feed === previousFeed && snapshot === shown) return
        val reset = feed !== previousFeed
        if (reset || snapshot.confirmed != shown.confirmed) {
            val follow = reset || (!transcriptScroll.canScrollVertically(1) && history.selectionStart == history.selectionEnd)
            if (!reset && snapshot.confirmed.startsWith(shown.confirmed)) {
                history.append(snapshot.confirmed, shown.confirmed.length, snapshot.confirmed.length)
            } else {
                history.text = snapshot.confirmed
            }
            if (follow) transcriptScroll.post { transcriptScroll.scrollTo(0, history.height) }
        }
        caption.text = snapshot.draft.ifEmpty { snapshot.hint }
        caption.setTextColor(if (snapshot.draft.isNotEmpty()) ACCENT else MUTED)
        val hasText = snapshot.confirmed.isNotEmpty() || snapshot.draft.isNotEmpty()
        copyText.isEnabled = hasText
        saveText.isEnabled = hasText
        copyText.alpha = if (hasText) 1f else 0.55f
        saveText.alpha = copyText.alpha
        shown = snapshot
        previousFeed = feed
    }

    private fun copyTranscript() {
        val start = history.selectionStart
        val end = history.selectionEnd
        val text = if (start >= 0 && end >= 0 && start != end) {
            history.text.subSequence(minOf(start, end), maxOf(start, end)).toString()
        } else RecordingService.transcriptFeed.snapshot.text()
        if (text.isNotEmpty()) getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Dictor", text))
    }

    @Suppress("DEPRECATION")
    private fun saveTranscript() {
        val text = RecordingService.transcriptFeed.snapshot.text()
        if (text.isEmpty() || pendingExport != null) return
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT))
        runCatching {
            val file = File.createTempFile("dictor-text-", ".txt", cacheDir)
            pendingExport = file.name
            file.writeText(text + "\n")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "Dictor_$stamp.txt"), EXPORT_TRANSCRIPT)
        }.onFailure {
            pendingExport?.let { name -> File(cacheDir, name).delete() }
            pendingExport = null
            Toast.makeText(this, "Не удалось подготовить TXT", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Native Activity result for system document pickers")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != EXPORT_TRANSCRIPT) return
        val file = pendingExport?.let { File(cacheDir, it) } ?: return
        pendingExport = null
        val destination = data?.data?.takeIf { resultCode == RESULT_OK }
        if (destination == null) {
            file.delete()
            return
        }
        thread(name = "Dictor TXT export") {
            val message = runCatching {
                val output = checkNotNull(contentResolver.openOutputStream(destination, "wt"))
                output.use { stream -> file.inputStream().use { it.copyTo(stream) } }
                "TXT сохранён"
            }.getOrElse { "Не удалось сохранить TXT" }
            file.delete()
            runOnUiThread { Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun select(value: Boolean) {
        selectedVoice = value
        render()
    }

    private fun toggle() {
        val state = RecordingService.state
        if (state.phase != RecordingService.Phase.READY) {
            startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(permissions.toTypedArray(), REQUEST_MIC)
        } else {
            startRecording()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, result: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, result)
        if (requestCode == REQUEST_MIC) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                startRecording()
            } else {
                localError = "Разрешите доступ к микрофону в настройках Android"
                render()
            }
        }
    }

    private fun startRecording() {
        localError = null
        startingAt = SystemClock.elapsedRealtime()
        try {
            startForegroundService(Intent(this, RecordingService::class.java)
                .setAction(RecordingService.ACTION_START).putExtra(RecordingService.EXTRA_VOICE, selectedVoice)
                .putExtra(RecordingService.EXTRA_LANGUAGE, transcriptionLanguages[language.selectedItem.toString()].orEmpty()))
        } catch (error: Exception) {
            startingAt = 0
            localError = "Ошибка записи\n${error.message}"
        }
        render()
    }

    private fun render() {
        val state = RecordingService.state
        val busy = state.phase != RecordingService.Phase.READY
        if (busy || state.error || SystemClock.elapsedRealtime() - startingAt > 2_000) startingAt = 0
        val starting = startingAt != 0L
        if (busy) selectedVoice = state.voice
        val stopping = state.phase == RecordingService.Phase.STOPPING
        val color = if (busy) STOP else BLUE
        val actionText = if (busy) "■  Стоп" else "●  Запись"
        action.isEnabled = !starting && !stopping
        manual.isEnabled = !busy && !starting
        voice.isEnabled = manual.isEnabled
        language.isEnabled = manual.isEnabled
        renderTranscript()
        if (action.text.toString() != actionText) action.text = actionText
        action.tintSurface(color, 13, if (busy) ERROR else ACCENT)
        manual.tintSurface(if (selectedVoice) PANEL else SELECTED, 8, if (selectedVoice) BORDER else SELECTED_BORDER)
        voice.tintSurface(if (selectedVoice) SELECTED else PANEL, 8, if (selectedVoice) SELECTED_BORDER else BORDER)
        val message = localError ?: if (starting) "Включаю микрофон…" else state.message
        if (status.text.toString() != message) status.text = message
        status.setTextColor(if (localError != null || state.error) ERROR else MUTED)
        val started = if (busy) state.started else startingAt
        if (started != 0L) {
            val seconds = (SystemClock.elapsedRealtime() - started) / 1_000
            timer.text = String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
        }
    }

    private fun centered(width: Int, height: Int, top: Int = 0) =
        LinearLayout.LayoutParams(dp(minOf(width, (resources.configuration.screenWidthDp - 28).coerceAtLeast(1))),
            if (height < 0) height else dp(height)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(top)
        }

    private fun menuWidth(width: Int, height: Int) =
        LinearLayout.LayoutParams(dp(minOf(width, (resources.configuration.screenWidthDp - 52).coerceAtLeast(1))), height)

    private fun card(fill: Int, edge: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(12))
        background = surface(fill, 10, edge)
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size.toFloat()
            gravity = Gravity.CENTER
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(text: String, size: Int, click: () -> Unit) =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = size.toFloat()
            stateListAnimator = null
            gravity = Gravity.CENTER
            setTextColor(TEXT)
            setPadding(0, 0, 0, 0)
            setOnClickListener { click() }
        }

    companion object {
        private const val REQUEST_MIC = 100
        private const val EXPORT_TRANSCRIPT = 101
    }
}
