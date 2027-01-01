package dev.klio.dictor

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringWriter
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportTransportTest {
    @Test
    fun emailAttachmentPreservesWavAcrossPartiallyFilledReads() {
        val wav = ByteArray(16_403) { index -> (index * 19).toByte() }
        val input = object : ByteArrayInputStream(wav) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 113))
        }
        val email = StringWriter()
        ExportTransport.writeEmail(email, "from@example.org", "to@example.org", "Dictor.wav", input) { false }
        val (headers, body) = email.toString().split("\r\n\r\n", limit = 2)
        assertTrue(headers.contains("Content-Disposition: attachment; filename=\"Dictor.wav\""))
        assertTrue(body.lineSequence().all { it.length <= 76 })
        assertArrayEquals(wav, Base64.getMimeDecoder().decode(body))
    }

    @Test
    fun emailStopsIfDestinationIsDisabledDuringUpload() {
        var checks = 0
        val input = ByteArrayInputStream(ByteArray(20_000))
        assertThrows(IOException::class.java) {
            ExportTransport.writeEmail(StringWriter(), "from@example.org", "to@example.org", "Dictor.wav", input) {
                ++checks > 1
            }
        }
        assertTrue(input.available() > 0)
    }

    @Test
    fun exportSettingsRejectHeaderInjectionAndUnencryptedPort() {
        val smtp = listOf("smtp.example.org", "465", "from@example.org", "app-password", "to@example.org")
        ExportTransport.validate(ExportRoute.EMAIL, smtp)
        assertThrows(IllegalArgumentException::class.java) {
            ExportTransport.validate(ExportRoute.EMAIL, smtp.dropLast(1) + "to@example.org\r\nBcc: other@example.org")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExportTransport.validate(ExportRoute.EMAIL, smtp.toMutableList().apply { set(1, "25") })
        }
        ExportTransport.validate(ExportRoute.TELEGRAM, listOf("123456:example-token", "-10012345"))
        assertThrows(IllegalArgumentException::class.java) {
            ExportTransport.validate(ExportRoute.TELEGRAM, listOf("123456:example-token?x=1", "-10012345"))
        }
    }
}
