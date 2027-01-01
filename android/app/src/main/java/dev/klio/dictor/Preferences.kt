package dev.klio.dictor

import android.content.Context
import android.net.Uri
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class VoiceSettings(
    val threshold: Float = 0.5f,
    val pauseSeconds: Float = 5f,
    val bufferMs: Int = 1024,
    val speechMs: Int = 256,
) {
    init {
        require(threshold in 0.1f..0.95f) { "Порог речи — от 0,10 до 0,95" }
        require(pauseSeconds in 0.2f..30f) { "Пауза — от 0,2 до 30 с" }
        require(bufferMs in 0..2000) { "Буфер — от 0 до 2000 мс" }
        require(speechMs in 32..1000) { "Минимум речи — от 32 до 1000 мс" }
    }

    private fun frames(millis: Int) = ceil(millis * RATE / (FRAME * 1000.0)).toInt()
    val silenceSamples get() = (pauseSeconds * RATE).roundToInt()
    val speechFrames get() = frames(speechMs)
    val bufferFrames get() = maxOf(speechFrames, frames(bufferMs))
}

internal class Preferences(context: Context) {
    private val data = context.getSharedPreferences("recording", Context.MODE_PRIVATE)

    val destination: Uri? get() = data.getString("destination", null)?.let(Uri::parse)
    val destinations: List<Uri?> get() = listOf(null) +
        data.getStringSet("folders", emptySet()).orEmpty().sorted().map(Uri::parse)

    fun choose(uri: Uri?, label: String? = null) {
        val paths = data.getStringSet("folders", emptySet()).orEmpty().toMutableSet()
        if (uri != null) paths.add(uri.toString())
        data.edit().putString("destination", uri?.toString()).putString("folderLabel", label)
            .putStringSet("folders", paths).apply()
    }

    val destinationLabel: String get() = data.getString("folderLabel", null) ?: RecordingStore.DEFAULT_FOLDER

    fun voice(): VoiceSettings = runCatching {
        VoiceSettings(data.getFloat("threshold", 0.5f), data.getFloat("pause", 5f),
            data.getInt("buffer", 1024), data.getInt("speech", 256))
    }.getOrDefault(VoiceSettings())

    fun save(settings: VoiceSettings) {
        data.edit().putFloat("threshold", settings.threshold).putFloat("pause", settings.pauseSeconds)
            .putInt("buffer", settings.bufferMs).putInt("speech", settings.speechMs).apply()
    }
}
