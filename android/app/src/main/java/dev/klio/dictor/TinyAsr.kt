package dev.klio.dictor

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal val transcriptionLanguages = linkedMapOf(
    "Русский" to "ru", "English" to "en", "Українська" to "uk", "Выключено" to "",
)

internal object TinyAsr {
    init { System.loadLibrary("dictor_tinyasr") }

    external fun load(modelPath: String, vadPath: String): Long
    external fun freeModel(model: Long)
    external fun start(model: Long, language: String): Long
    external fun push(session: Long, pcm: FloatArray, count: Int): ByteArray
    external fun finish(session: Long): ByteArray
    external fun freeSession(session: Long)
}

internal class Transcript(
    private val context: Context,
    private val language: String,
    private val feed: TranscriptFeed,
) {
    private data class Chunk(val path: File?, val samples: ShortArray? = null, val offset: Int = 0, val count: Int = 0)

    private val queue = ArrayBlockingQueue<Chunk>(512)
    private val failed = AtomicBoolean(false)
    private val worker = thread(name = "Dictor TinyASR") { run() }

    // The writer hands over immutable capture frames, including VAD pre-roll and rotation slices.
    fun accept(path: File, pcm: ShortArray?, offset: Int, count: Int) {
        if (!failed.get() && !queue.offer(Chunk(path, pcm, offset, count))) failed.set(true)
    }

    fun close() {
        while (worker.isAlive && !failed.get()) {
            if (queue.offer(Chunk(null), 100, TimeUnit.MILLISECONDS)) break
        }
        worker.join()
        if (!failed.get() && feed.snapshot.confirmed.isNotEmpty()) feed.hint("")
    }

    private fun run() {
        try {
            feed.hint("Загружаю TinyASR…")
            // Android's resource packager expands .gz assets and removes that extension.
            val weights = assetFile("en-ru-uk-v1.tzf") { context.assets.open("tinyasr/en-ru-uk.tzf") }
            val vad = assetFile("silero-v6.onnx") { context.assets.open("silero_vad.onnx") }
            val model = TinyAsr.load(weights.path, vad.path)
            var file: RandomAccessFile? = null
            var offset = 0L
            try {
                feed.hint("Жду речь для расшифровки…")
                while (!failed.get()) {
                    val first = queue.take()
                    val wav = first.path ?: return
                    val output = file ?: openTranscript(wav.name).also { file = it }
                    offset += decode(model, first, output, offset)
                }
                feed.hint("TinyASR не успевает за записью. WAV сохранён.")
            } finally {
                try {
                    file?.close()
                } finally {
                    TinyAsr.freeModel(model)
                }
            }
        } catch (error: Exception) {
            failed.set(true)
            feed.hint("Ошибка TinyASR: " + error.message.orEmpty())
            android.util.Log.e("Dictor", "Ошибка TinyASR", error)
        } catch (error: LinkageError) {
            failed.set(true)
            feed.hint("TinyASR недоступен на этом устройстве")
            android.util.Log.e("Dictor", "Не загрузился TinyASR", error)
        }
    }

    private fun assetFile(name: String, open: () -> InputStream): File {
        val target = File(context.cacheDir, name)
        if (target.isFile && target.length() > 0) return target
        val pending = File.createTempFile("tinyasr-", ".part", context.cacheDir)
        try {
            open().use { input -> pending.outputStream().use { input.copyTo(it) } }
            check(pending.renameTo(target)) { "Не удалось подготовить модель" }
        } finally {
            pending.delete()
        }
        return target
    }

    private fun openTranscript(wavName: String): RandomAccessFile {
        val target = transcriptFile(context, wavName)
        check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        check(target.createNewFile()) { "TXT для этой записи уже существует" }
        return RandomAccessFile(target, "rw")
    }

    private fun decode(model: Long, first: Chunk, file: RandomAccessFile, offset: Long): Long {
        val session = TinyAsr.start(model, language)
        try {
            val part = checkNotNull(first.path)
            val pcm = FloatArray(RATE * 320 / 1000)
            var used = 0
            var chunk = first
            val phrases = StringBuilder()
            var draft = ""
            var received = 0L
            val partStart = file.filePointer
            val startSeconds = offset.toDouble() / RATE

            fun apply(json: ByteArray, finished: Boolean = false) {
                val previous = draft
                var changed = false
                var replace = false
                val timed = StringBuilder()
                val events = JSONArray(json.toString(Charsets.UTF_8))
                for (i in 0 until events.length()) {
                    val event = events.getJSONObject(i)
                    when (val type = event.getString("type")) {
                        "commit", "replace" -> {
                            if (type == "replace") {
                                phrases.clear()
                                timed.clear()
                                replace = true
                                changed = true
                            }
                            draft = ""
                            val words = event.getJSONArray("words")
                            if (words.length() > 0) {
                                val text = wordsText(words)
                                val start = timestamp(startSeconds + words.getJSONObject(0).getDouble("start"))
                                val end = timestamp(startSeconds + words.getJSONObject(words.length() - 1).getDouble("end"))
                                phrases.appendLine(text)
                                timed.appendLine("[$start - $end] $text")
                                changed = true
                            }
                        }
                        "partial" -> {
                            draft = wordsText(event.getJSONArray("open"), event.getJSONArray("tail"))
                        }
                    }
                }
                if (finished) draft = ""
                if (changed || previous != draft) feed.update(part.name, if (changed) phrases.toString() else null, draft)
                if (replace) file.seek(partStart)
                if (timed.isNotEmpty()) file.write(timed.toString().toByteArray(Charsets.UTF_8))
                if (replace) file.setLength(file.filePointer)
            }

            while (!failed.get()) {
                val samples = chunk.samples
                if (samples == null) {
                    if (used > 0) apply(TinyAsr.push(session, pcm, used))
                    apply(TinyAsr.finish(session), finished = true)
                    if (phrases.isEmpty()) feed.hint("Речь не распознана")
                    return received
                }
                received += chunk.count
                for (index in chunk.offset until chunk.offset + chunk.count) {
                    pcm[used++] = samples[index] / 32768f
                    if (used == pcm.size) {
                        apply(TinyAsr.push(session, pcm, used))
                        used = 0
                    }
                }
                chunk = queue.take()
                check(chunk.path == part) { "Нарушена последовательность частей WAV" }
            }
            return received
        } finally {
            TinyAsr.freeSession(session)
        }
    }

    private fun wordsText(vararg lists: JSONArray): String = buildString {
        for (list in lists) {
            for (i in 0 until list.length()) {
                val word = list.getJSONObject(i)
                if (isNotEmpty() && !word.optBoolean("join")) append(' ')
                append(word.getString("text"))
            }
        }
    }.trim()

    private fun timestamp(value: Double): String {
        val seconds = value.toInt().coerceAtLeast(0)
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
    }
}

private val sessionPart = Regex("(.+)_s\\d+_p\\d+")

internal fun transcriptName(wavName: String): String {
    val stem = File(wavName).name.substringBeforeLast('.')
    return (sessionPart.matchEntire(stem)?.groupValues?.get(1) ?: stem) + ".txt"
}

internal fun transcriptFile(context: Context, wavName: String): File =
    File(File(context.filesDir, "transcripts"), transcriptName(wavName))
