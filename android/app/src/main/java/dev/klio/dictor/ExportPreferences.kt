package dev.klio.dictor

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray

internal enum class ExportRoute(val title: String) {
    TELEGRAM("Telegram"),
    EMAIL("Почта"),
}

internal class ExportPreferences(context: Context) {
    private val data = context.getSharedPreferences("auto_export", Context.MODE_PRIVATE)

    fun revision(route: ExportRoute): String? = data.getString(route.name, null)

    fun fields(route: ExportRoute, revision: String): List<String>? = synchronized(lock) {
        if (revision(route) != revision) return@synchronized null
        val encrypted = Base64.getDecoder().decode(checkNotNull(data.getString(revision, null)))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, encrypted.copyOf(12)))
        val json = JSONArray(cipher.doFinal(encrypted, 12, encrypted.size - 12).decodeToString())
        List(json.length(), json::getString)
    }

    fun save(route: ExportRoute, fields: List<String>?) {
        synchronized(lock) {
            val editor = data.edit()
            revision(route)?.let { editor.remove(it) }
            if (fields == null) {
                editor.remove(route.name)
            } else {
                val revision = UUID.randomUUID().toString()
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key())
                val encrypted = cipher.iv + cipher.doFinal(JSONArray(fields).toString().encodeToByteArray())
                editor.putString(route.name, revision).putString(revision, Base64.getEncoder().encodeToString(encrypted))
            }
            check(editor.commit()) { "Не удалось сохранить автоэкспорт" }
        }
    }

    private fun key(): SecretKey = synchronized(lock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build())
                generateKey()
            }
    }

    private companion object {
        const val KEY = "dictor_auto_export"
        val lock = Any()
    }
}
