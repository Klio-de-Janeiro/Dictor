package dev.klio.dictor

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.UUID

internal class Segments(
    private val directory: File,
    private val voice: Boolean,
    private val saved: (File) -> Unit,
    private val recording: (Boolean) -> Unit,
    private val limit: Int = MAX_SAMPLES,
    settings: VoiceSettings = VoiceSettings(),
    private val transcript: ((File, ShortArray?, Int, Int) -> Unit)? = null,
) {
    private val speechFrames = settings.speechFrames
    private val bufferFrames = settings.bufferFrames
    private val silenceLimit = settings.silenceSamples
    private val beforeSpeech = ArrayDeque<ShortArray>()
    private val session = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) +
        "_" + UUID.randomUUID().toString().replace("-", "").take(12)
    private var part: WavPart? = null
    private var prefix: String? = null
    private var chapter = 0
    private var index = 0
    private var silent = 0
    private var speech = 0

    init {
        if (!voice) begin()
    }

    private fun begin() {
        prefix = "${session}_s${(++chapter).toString().padStart(3, '0')}"
        index = 0
        silent = 0
        recording(true)
    }

    fun accept(pcm: ShortArray, detected: Boolean) {
        if (!voice) {
            write(pcm, pcm.size)
            return
        }
        if (prefix == null) {
            remember(pcm)
            speech = if (detected) speech + 1 else 0
            if (speech >= speechFrames) {
                begin()
                beforeSpeech.forEach { write(it, it.size) }
                beforeSpeech.clear()
            }
            return
        }
        if (detected) silent = 0
        val count = if (detected) pcm.size else minOf(pcm.size, silenceLimit - silent)
        write(pcm, count)
        if (!detected) {
            silent += count
            if (silent == silenceLimit) {
                finishPart()
                prefix = null
                speech = 0
                if (count < pcm.size) remember(pcm.copyOfRange(count, pcm.size))
                recording(false)
            }
        }
    }

    fun finish(tail: ShortArray? = null) {
        try {
            if (prefix != null && tail != null) write(tail, tail.size)
        } finally {
            finishPart()
        }
    }

    private fun remember(pcm: ShortArray) {
        if (beforeSpeech.size == bufferFrames) beforeSpeech.removeFirst()
        beforeSpeech.addLast(pcm)
    }

    private fun write(pcm: ShortArray, size: Int) {
        var offset = 0
        while (offset < size) {
            val current = part ?: WavPart(
                File(directory, "${prefix}_p${(++index).toString().padStart(3, '0')}.wav")
            ).also { part = it }
            val count = minOf(size - offset, limit - current.samples)
            current.write(pcm, offset, count)
            transcript?.invoke(current.target, pcm, offset, count)
            offset += count
            if (current.samples == limit) finishPart()
        }
    }

    private fun finishPart() {
        val current = part ?: return
        part = null
        val file = current.finish()
        transcript?.invoke(file, null, 0, 0)
        saved(file)
    }
}
