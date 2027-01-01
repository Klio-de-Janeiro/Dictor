package dev.klio.dictor

import java.io.IOException
import java.io.InputStream
import java.io.Writer
import java.net.URL
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import org.apache.commons.net.smtp.AuthenticatingSMTPClient
import org.apache.commons.net.smtp.AuthenticatingSMTPClient.AUTH_METHOD
import org.json.JSONObject

internal class DeliveryRejected(message: String) : IOException(message)

internal object ExportTransport {
    private const val TIMEOUT_MS = 30_000
    private const val TELEGRAM_BYTES = 50_000_000L
    private val tokenPattern = Regex("[0-9]+:[A-Za-z0-9_-]+")
    private val chatPattern = Regex("-?[0-9]+|@[A-Za-z0-9_]+")
    private val hostPattern = Regex("[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?")
    private val mailPattern = Regex("[A-Za-z0-9.!#%&'*+/=?^_`{|}~-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    data class TelegramChat(val id: String, val title: String)

    fun telegramChats(token: String): List<TelegramChat> {
        require(tokenPattern.matches(token)) { "Сначала укажите токен бота" }
        val connection = telegramConnection(token, "getUpdates")
        try {
            val updates = telegramResponse(connection).getJSONArray("result")
            return (0 until updates.length()).mapNotNull { index ->
                val update = updates.getJSONObject(index)
                val event = update.optJSONObject("message") ?: update.optJSONObject("channel_post")
                    ?: update.optJSONObject("my_chat_member")
                val chat = event?.optJSONObject("chat") ?: return@mapNotNull null
                val id = chat.getLong("id").toString()
                val title = chat.optString("title").ifBlank { chat.optString("first_name") }.ifBlank { id }
                TelegramChat(id, title)
            }.distinctBy { it.id }
        } finally {
            connection.disconnect()
        }
    }

    fun validate(route: ExportRoute, fields: List<String>) {
        when (route) {
            ExportRoute.TELEGRAM -> {
                require(tokenPattern.matches(fields[0])) { "Укажите токен бота из BotFather" }
                require(chatPattern.matches(fields[1])) { "Укажите числовой Chat ID или @имя канала" }
            }
            ExportRoute.EMAIL -> {
                require(hostPattern.matches(fields[0])) { "Укажите SMTP-сервер без https:// и порта" }
                require(fields[1] == "465" || fields[1] == "587") { "Выберите порт 465 (TLS) или 587 (STARTTLS)" }
                require(mailPattern.matches(fields[2])) { "Проверьте адрес отправителя" }
                require(fields[3].isNotBlank() && fields[3].none(Char::isISOControl)) { "Укажите пароль приложения" }
                require(mailPattern.matches(fields[4])) { "Проверьте адрес получателя" }
            }
        }
    }

    fun telegram(fields: List<String>, name: String, size: Long, wav: InputStream, stopped: () -> Boolean) {
        if (size > TELEGRAM_BYTES) throw DeliveryRejected("Telegram принимает WAV размером до 50 МБ")
        val (token, chat) = fields
        val boundary = "dictor-${UUID.randomUUID()}"
        val filename = safeFilename(name)
        val header = ("--$boundary\r\nContent-Disposition: form-data; name=\"chat_id\"\r\n\r\n$chat\r\n" +
            "--$boundary\r\nContent-Disposition: form-data; name=\"document\"; filename=\"$filename\"\r\n" +
            "Content-Type: audio/wav\r\n\r\n").encodeToByteArray()
        val footer = "\r\n--$boundary--\r\n".encodeToByteArray()
        val connection = telegramConnection(token, "sendDocument")
        try {
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(size + header.size + footer.size)
            connection.outputStream.use { output ->
                output.write(header)
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    if (stopped()) throw IOException("Отправка остановлена")
                    val count = wav.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.write(footer)
            }
            telegramResponse(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun telegramConnection(token: String, method: String) =
        (URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
        }

    private fun telegramResponse(connection: HttpsURLConnection): JSONObject {
        val code = connection.responseCode
        if (code == 429 || code >= 500) throw IOException("Telegram HTTP $code")
        if (code !in 200..299) {
            throw DeliveryRejected(when (code) {
                400, 403 -> "Проверьте Chat ID, нажмите Start у бота или добавьте его в чат"
                401, 404 -> "Проверьте токен Telegram-бота"
                409 -> "Бот уже подключён к другому сервису. Укажите Chat ID вручную"
                413 -> "Telegram отклонил WAV из-за размера"
                else -> "Telegram отклонил запрос (HTTP $code)"
            })
        }
        val response = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        if (!response.optBoolean("ok")) throw DeliveryRejected("Telegram отклонил запрос")
        return response
    }

    fun email(fields: List<String>, name: String, wav: InputStream, stopped: () -> Boolean) {
        val (host, port, sender, password, recipient) = fields
        val implicit = port == "465"
        val smtp = AuthenticatingSMTPClient(implicit, SSLContext.getDefault()).apply {
            setEndpointCheckingEnabled(true)
            setConnectTimeout(TIMEOUT_MS)
            setDefaultTimeout(TIMEOUT_MS)
        }
        fun requireReply(accepted: Boolean, reason: String) {
            if (!accepted) {
                if (smtp.replyCode in 400..499) throw IOException("SMTP ${smtp.replyCode}")
                throw DeliveryRejected("$reason (SMTP ${smtp.replyCode})")
            }
        }
        try {
            smtp.connect(host, port.toInt())
            requireReply(smtp.ehlo("localhost") == 250, "SMTP не ответил на приветствие")
            if (!implicit) {
                requireReply(smtp.execTLS(), "SMTP не поддерживает STARTTLS")
                requireReply(smtp.ehlo("localhost") == 250, "Не удалось начать защищённый SMTP-сеанс")
            }
            if (stopped()) throw IOException("Отправка остановлена")
            val auth = if (smtp.replyStrings.any {
                    it.drop(4).startsWith("AUTH ", ignoreCase = true) &&
                        it.drop(9).split(' ').any { mechanism -> mechanism.equals("PLAIN", true) }
                }) AUTH_METHOD.PLAIN else AUTH_METHOD.LOGIN
            requireReply(smtp.auth(auth, sender, password), "Проверьте SMTP-логин и пароль приложения")
            requireReply(smtp.setSender(sender), "SMTP отклонил адрес отправителя")
            requireReply(smtp.addRecipient(recipient), "SMTP отклонил адрес получателя")
            val output = smtp.sendMessageData()
            requireReply(output != null, "SMTP не принял письмо")
            val writer = checkNotNull(output)
            writeEmail(writer, sender, recipient, name, wav, stopped)
            writer.close()
            requireReply(smtp.completePendingCommand(), "SMTP отклонил письмо. Проверьте лимит вложений")
        } finally {
            if (smtp.isConnected) runCatching { smtp.disconnect() }
        }
    }

    internal fun writeEmail(
        writer: Writer,
        sender: String,
        recipient: String,
        name: String,
        wav: InputStream,
        stopped: () -> Boolean,
    ) {
        val filename = safeFilename(name)
        val date = ZonedDateTime.now().format(DateTimeFormatter.RFC_1123_DATE_TIME)
        writer.write("From: <$sender>\r\nTo: <$recipient>\r\nDate: $date\r\n" +
            "Subject: Dictor - $filename\r\nMIME-Version: 1.0\r\nContent-Type: audio/wav\r\n" +
            "Content-Disposition: attachment; filename=\"$filename\"\r\nContent-Transfer-Encoding: base64\r\n\r\n")
        val buffer = ByteArray(57 * 128)
        val encoder = Base64.getMimeEncoder()
        while (true) {
            if (stopped()) throw IOException("Отправка остановлена")
            var count = 0
            while (count < buffer.size) {
                val read = wav.read(buffer, count, buffer.size - count)
                if (read < 0) break
                count += read
            }
            if (count == 0) break
            writer.write(encoder.encodeToString(if (count == buffer.size) buffer else buffer.copyOf(count)))
            writer.write("\r\n")
        }
        if (stopped()) throw IOException("Отправка остановлена")
    }

    private fun safeFilename(name: String) = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
}
