package dev.klio.dictor

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal class RecordingService : Service() {
    enum class Phase { READY, STARTING, WAITING, RECORDING, STOPPING }
    data class State(
        val phase: Phase = Phase.READY,
        val voice: Boolean = false,
        val started: Long = 0,
        val message: String = "Готов",
        val error: Boolean = false,
    )

    private val stop = AtomicBoolean(false)
    @Volatile private var input: AudioRecord? = null
    private var active = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Запись Dictor", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!active) start(intent.getBooleanExtra(EXTRA_VOICE, false),
                intent.getStringExtra(EXTRA_LANGUAGE).orEmpty().takeIf { it in transcriptionLanguages.values }.orEmpty())
            ACTION_STOP -> if (active) requestStop() else stopSelf()
            else -> if (!active) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start(voice: Boolean, language: String) {
        stop.set(false)
        val feed = TranscriptFeed(if (language.isEmpty()) "Распознавание выключено" else "Подготовка TinyASR…")
        transcriptFeed = feed
        state = State(Phase.STARTING, voice, SystemClock.elapsedRealtime(), "Включаю микрофон…")
        try {
            val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            startForeground(NOTIFICATION_ID, notification(state.message), type)
        } catch (error: Exception) {
            state = State(voice = voice, message = message(error), error = true)
            stopSelf()
            return
        }
        active = true
        thread(name = "Dictor microphone") { capture(voice, language, feed) }
    }

    private fun requestStop() {
        stop.set(true)
        show(Phase.STOPPING, "Сохраняю…")
    }

    override fun onDestroy() {
        stop.set(true)
        runCatching { input?.stop() }
        super.onDestroy()
    }

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun capture(voice: Boolean, language: String, feed: TranscriptFeed) {
        val failure = AtomicReference<Throwable?>()
        val savedToDefault = AtomicBoolean(false)
        val fallback: () -> Unit = { savedToDefault.set(true) }
        val readingDone = AtomicBoolean(false)
        val queued = ArrayBlockingQueue<ShortArray>(128)
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Dictor:recording")
        var vad: Silero? = null
        var writer: Thread? = null
        var transcript: Transcript? = null

        fun fail(error: Throwable) {
            if (failure.compareAndSet(null, error)) Log.e("Dictor", "Ошибка записи", error)
        }

        try {
            wakeLock.acquire()
            val preferences = Preferences(this)
            val destination = preferences.destination
            val voiceSettings = preferences.voice()
            val export = ExportPreferences(this)
            val exportRevisions = ExportRoute.entries.mapNotNull { route ->
                export.revision(route)?.let { route to it }
            }.toMap()
            val directory = RecordingStore.prepare(this, destination)
            RecordingStore.recoverInBackground(applicationContext, fallback, ::fail)
            vad = if (voice) Silero(this, voiceSettings.threshold) else null
            if (!stop.get()) {
                val detector = vad
                val microphone = openInput()
                input = microphone
                microphone.startRecording()
                check(microphone.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Микрофон не запустился" }
                val recognition = language.takeIf(String::isNotEmpty)?.let {
                    Transcript(applicationContext, it, feed)
                }
                transcript = recognition
                if (voice) show(Phase.WAITING, "Жду речь")
                writer = thread(name = "Dictor WAV") {
                    val segments = Segments(directory, voice,
                        { file -> RecordingStore.enqueue(applicationContext, file, destination, exportRevisions, fallback, ::fail) },
                        { saving ->
                            if (saving) show(Phase.RECORDING, "Идёт запись")
                            else show(Phase.WAITING, "Жду речь")
                        }, settings = voiceSettings, transcript = recognition?.let { it::accept })
                    var tail: ShortArray? = null
                    try {
                        while (!readingDone.get() || queued.isNotEmpty()) {
                            val pcm = queued.poll(40, TimeUnit.MILLISECONDS) ?: continue
                            if (pcm.size == FRAME) segments.accept(pcm, detector?.detects(pcm) ?: false)
                            else tail = pcm
                        }
                    } catch (error: Throwable) {
                        fail(error)
                    } finally {
                        runCatching { segments.finish(tail) }.onFailure(::fail)
                    }
                }
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                var frame = ShortArray(FRAME)
                var offset = 0
                while (!stop.get() && failure.get() == null) {
                    val count = microphone.read(frame, offset, FRAME - offset, AudioRecord.READ_BLOCKING)
                    if (count < 0) {
                        if (stop.get()) break
                        error("Ошибка чтения микрофона ($count)")
                    }
                    offset += count
                    if (offset == FRAME) {
                        check(queued.offer(frame)) { "Переполнение очереди записи" }
                        frame = ShortArray(FRAME)
                        offset = 0
                    }
                }
                if (offset > 0 && failure.get() == null) {
                    check(queued.offer(frame.copyOf(offset))) { "Переполнение очереди записи" }
                }
            }
        } catch (error: Throwable) {
            fail(error)
        } finally {
            val microphone = input
            input = null
            runCatching { microphone?.stop() }
            runCatching { microphone?.release() }
            readingDone.set(true)
            show(Phase.STOPPING, "Сохраняю…")
            writer?.join()
            transcript?.close()
            runCatching { vad?.close() }.onFailure(::fail)
            runCatching { RecordingStore.awaitPublished() }.onFailure(::fail)
            if (wakeLock.isHeld) wakeLock.release()
            val error = failure.get()
            mainExecutor.execute {
                active = false
                val status = error?.let(::message) ?: if (savedToDefault.get())
                    "Выбранная папка недоступна. WAV сохранён в Music/Dictor." else "Готов"
                state = State(voice = voice, message = status, error = error != null)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openInput(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "Микрофон не поддерживает запись 16 кГц" }
        val manager = getSystemService(AudioManager::class.java)
        val source = if (manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") {
            MediaRecorder.AudioSource.UNPROCESSED
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        for (candidate in listOf(source, MediaRecorder.AudioSource.MIC).distinct()) {
            val audio = AudioRecord(candidate, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 2 * 8))
            if (audio.state == AudioRecord.STATE_INITIALIZED) return audio
            audio.release()
        }
        error("Микрофон недоступен")
    }

    private fun show(phase: Phase, text: String) {
        if (phase != Phase.STOPPING && stop.get()) return
        mainExecutor.execute {
            if (!active || (phase != Phase.STOPPING && stop.get())) return@execute
            state = state.copy(phase = phase, message = text)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val finish = PendingIntent.getService(this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Dictor")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Стоп", finish).build())
            .build()
    }

    private fun message(error: Throwable): String = "Ошибка записи\n${error.message ?: error.javaClass.simpleName}"

    companion object {
        const val ACTION_START = "dev.klio.dictor.START"
        const val ACTION_STOP = "dev.klio.dictor.STOP"
        const val EXTRA_VOICE = "voice"
        const val EXTRA_LANGUAGE = "language"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1901
        @Volatile var state = State()
            private set
        @Volatile var transcriptFeed = TranscriptFeed()
            private set
    }
}
