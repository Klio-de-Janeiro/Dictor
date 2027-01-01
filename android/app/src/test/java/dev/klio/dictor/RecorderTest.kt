package dev.klio.dictor

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecorderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun twoGaplessTenMinuteRotationsInBothModes() {
        for (voice in listOf(false, true)) {
            val files = mutableListOf<File>()
            val segments = Segments(temp.newFolder(), voice, files::add, {})
            val total = MAX_SAMPLES * 2 + 3_219
            fun sample(position: Int) = ((position * 2791L % 64001) - 32000).toShort()
            var fed = 0
            while (fed + FRAME <= total) {
                segments.accept(ShortArray(FRAME) { sample(fed + it) }, true)
                fed += FRAME
            }
            segments.finish(ShortArray(total - fed) { sample(fed + it) })

            assertEquals(3, files.size)
            assertEquals(1, files.map { transcriptName(it.name) }.distinct().size)
            var position = 0
            for ((index, file) in files.withIndex()) {
                RandomAccessFile(file, "r").use { wav ->
                    wav.seek(24)
                    assertEquals(RATE, Integer.reverseBytes(wav.readInt()))
                    wav.seek(40)
                    val size = Integer.reverseBytes(wav.readInt())
                    assertEquals(if (index < 2) MAX_SAMPLES * 2 else 3219 * 2, size)
                    assertEquals(size + 44L, wav.length())
                    val buffer = ByteArray(8192)
                    var left = size
                    while (left > 0) {
                        val count = minOf(left, buffer.size)
                        wav.readFully(buffer, 0, count)
                        val values = ByteBuffer.wrap(buffer, 0, count).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val expected = ShortArray(count / 2) { sample(position + it) }
                        val actual = ShortArray(count / 2).also { values.get(it) }
                        assertArrayEquals(expected, actual)
                        position += count / 2
                        left -= count
                    }
                }
            }
            assertEquals(total, position)
        }
    }

    @Test fun customVoiceSettingsApplyToTheActualWav() {
        val files = mutableListOf<File>()
        val settings = VoiceSettings(0.65f, pauseSeconds = 0.2f, bufferMs = 0, speechMs = 32)
        val segments = Segments(temp.newFolder(), true, files::add, {}, settings = settings)
        repeat(10) { segments.accept(ShortArray(FRAME), false) }
        segments.accept(ShortArray(FRAME) { 9 }, true)
        repeat(7) { segments.accept(ShortArray(FRAME), false) }
        segments.finish()
        assertEquals(1, files.size)
        val expected = ShortArray(FRAME) { 9 } + ShortArray(3200)
        assertArrayEquals(expected, samples(files.single()))
    }

    @Test fun exactSplitHasNoEmptyFile() {
        val files = mutableListOf<File>()
        val segments = Segments(temp.newFolder(), false, files::add, {}, FRAME)
        segments.accept(ShortArray(FRAME) { 19 }, false)
        segments.finish()
        assertEquals(1, files.size)
        assertEquals(44L + FRAME * 2, files.single().length())
    }

    @Test fun transcriptInputMatchesEachSavedWav() {
        val files = mutableListOf<File>()
        val parts = mutableMapOf<File, MutableList<Short>>()
        val closed = mutableListOf<File>()
        val segments = Segments(temp.newFolder(), true, files::add, {}, FRAME * 2 + 17,
            transcript = { file, pcm, offset, count ->
                if (pcm == null) {
                    assertArrayEquals(parts.getValue(file).toShortArray(), samples(file))
                    closed.add(file)
                } else {
                    assertFalse(file in closed)
                    parts.getOrPut(file) { mutableListOf() }.addAll(pcm.copyOfRange(offset, offset + count).asList())
                }
            })
        repeat(4) { segments.accept(ShortArray(FRAME) { 2 }, false) }
        repeat(8) { segments.accept(ShortArray(FRAME) { 5 }, true) }
        segments.finish(ShortArray(31) { 7 })
        assertEquals(files, closed)
        assertTrue(files.size > 1)
    }

    @Test fun voiceSilenceCanCrossASplitAndNextSpeechStartsAFile() {
        val files = mutableListOf<File>()
        val states = mutableListOf<Boolean>()
        val segments = Segments(temp.newFolder(), true, files::add, states::add, FRAME * 32)
        fun feed(frames: Int, value: Short, speech: Boolean = false) {
            repeat(frames) { segments.accept(ShortArray(FRAME) { value }, speech) }
        }
        feed(40, 2)
        assertTrue(files.isEmpty())
        feed(8, 5, true)
        feed(170, 2)
        assertEquals(listOf(true, false), states)
        val previousCount = files.size
        feed(8, 5, true)
        segments.finish(ShortArray(31) { 7 })

        assertEquals(1, files.take(previousCount).map { it.name.substringBeforeLast("_p") }.distinct().size)
        assertEquals(1, files.drop(previousCount).map { it.name.substringBeforeLast("_p") }.distinct().size)
        assertEquals(1, files.map { transcriptName(it.name) }.distinct().size)
        val first = files.take(previousCount).flatMap { samples(it).asList() }.toShortArray()
        val next = files.drop(previousCount).flatMap { samples(it).asList() }.toShortArray()
        assertArrayEquals(ShortArray(24 * FRAME) { 2 } + ShortArray(8 * FRAME) { 5 } +
            ShortArray(SILENCE_SAMPLES) { 2 }, first)
        val remainingSilence = 170 * FRAME - SILENCE_SAMPLES
        assertArrayEquals(ShortArray(remainingSilence) { 2 } + ShortArray(8 * FRAME) { 5 } +
            ShortArray(31) { 7 }, next)
    }

    @Test fun recoveryRepairsTheHeaderAndDiscardsIncompleteSample() {
        val path = File(temp.newFolder(), "interrupted.wav")
        val data = ShortArray(FRAME) { 3 }
        WavPart(path).apply {
            write(data, 0, data.size)
            finish()
        }
        val work = File(path.path + ".part")
        assertTrue(path.renameTo(work))
        RandomAccessFile(work, "rw").use {
            it.seek(40)
            it.writeInt(0)
            it.seek(it.length())
            it.writeByte(1)
        }
        WavPart.recover(work)
        assertArrayEquals(data, samples(path))
        assertFalse(work.exists())
        assertEquals(44L + FRAME * 2, path.length())
    }

    private fun samples(file: File): ShortArray {
        val bytes = file.readBytes()
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(bytes.size - 44, data.getInt(40))
        val result = ShortArray((bytes.size - 44) / 2)
        data.position(44)
        data.asShortBuffer().get(result)
        return result
    }
}
