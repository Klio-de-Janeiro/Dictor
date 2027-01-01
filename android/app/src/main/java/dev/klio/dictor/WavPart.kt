package dev.klio.dictor

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

internal const val RATE = 16_000
internal const val FRAME = 512
internal const val MAX_SAMPLES = RATE * 600
internal const val SILENCE_SAMPLES = RATE * 5

internal class WavPart(val target: File) {
    private val work = File(target.path + ".part")
    private val output: RandomAccessFile
    private var buffer = ByteArray(FRAME * 2)
    var samples = 0
        private set

    init {
        check(!target.exists() && work.createNewFile()) { "Файл записи уже существует" }
        output = RandomAccessFile(work, "rw")
        try {
            output.write(header(0))
        } catch (error: Exception) {
            output.close()
            throw error
        }
    }

    fun write(pcm: ShortArray, offset: Int, count: Int) {
        if (buffer.size < count * 2) buffer = ByteArray(count * 2)
        for (index in 0 until count) {
            val value = pcm[offset + index].toInt()
            buffer[2 * index] = value.toByte()
            buffer[2 * index + 1] = (value shr 8).toByte()
        }
        output.write(buffer, 0, count * 2)
        samples += count
    }

    fun finish(): File {
        output.use {
            it.seek(0)
            it.setLength(44L + samples * 2L)
            it.write(header(samples * 2))
            it.fd.sync()
        }
        Files.move(work.toPath(), target.toPath())
        return target
    }

    companion object {
        private fun header(size: Int): ByteArray = ByteBuffer.allocate(44)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
            .array()

        fun recover(work: File) {
            val target = File(work.path.removeSuffix(".part"))
            if (target.exists()) return
            RandomAccessFile(work, "rw").use {
                val size = (it.length() - 44) / 2 * 2
                if (size !in 2L..(MAX_SAMPLES * 2L)) return
                val actual = ByteArray(44)
                it.readFully(actual)
                val expected = header(0)
                if (!actual.copyOfRange(0, 4).contentEquals(expected.copyOfRange(0, 4)) ||
                    !actual.copyOfRange(8, 40).contentEquals(expected.copyOfRange(8, 40))
                ) return
                it.setLength(44 + size)
                it.seek(0)
                it.write(header(size.toInt()))
            }
            Files.move(work.toPath(), target.toPath())
        }
    }
}
