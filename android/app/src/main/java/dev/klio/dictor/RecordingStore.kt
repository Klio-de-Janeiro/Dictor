package dev.klio.dictor

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

internal object RecordingStore {
    const val DEFAULT_FOLDER = "Music/Dictor"
    private const val PUBLIC_FOLDER = "$DEFAULT_FOLDER/"
    private const val WAV = "audio/wav"
    private val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val publisher = Executors.newSingleThreadExecutor()
    private var prepared = false

    data class Clip(val uri: Uri, val name: String, val modified: Long, val size: Long = 0)
    data class Library(val clips: List<Clip>, val unavailableFolders: Boolean)

    private fun staging(context: Context, folder: Uri?): File {
        val root = File(context.filesDir, "recordings")
        if (folder == null) return root
        val hash = MessageDigest.getInstance("SHA-256").digest(folder.toString().toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(root, hash)
    }

    @Synchronized
    fun prepare(context: Context, folder: Uri? = null): File {
        val root = staging(context, null)
        if (!prepared) {
            (listOf(root) + root.listFiles(File::isDirectory).orEmpty()).forEach { directory ->
                files(directory, ".wav.part").forEach(WavPart::recover)
            }
            prepared = true
        }
        return staging(context, folder).also {
            check(it.isDirectory || it.mkdirs() || it.isDirectory) { "Не удалось открыть папку записей" }
        }
    }

    fun recoverInBackground(
        context: Context,
        fallback: () -> Unit = {},
        warning: (Exception) -> Unit,
    ) {
        publisher.execute {
            try {
                prepare(context)
                for (folder in Preferences(context).destinations) {
                    files(staging(context, folder), ".wav").forEach { publish(context, it, folder, fallback) }
                }
            } catch (error: Exception) {
                warning(error)
            }
        }
    }

    private fun files(directory: File, suffix: String): List<File> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(suffix) }.orEmpty().sortedBy { it.name }

    fun enqueue(
        context: Context,
        file: File,
        folder: Uri?,
        fallback: () -> Unit,
        warning: (Exception) -> Unit,
    ) {
        publisher.execute {
            try {
                publish(context, file, folder, fallback)
            } catch (error: Exception) {
                warning(error)
            }
        }
    }

    fun awaitPublished() {
        publisher.submit {}.get()
    }

    fun directoryLabel(context: Context, folder: Uri): String {
        val id = DocumentsContract.getTreeDocumentId(folder)
        if (folder.authority == "com.android.externalstorage.documents" && id.startsWith("primary:")) {
            return id.substringAfter(':')
        }
        val document = treeDocument(folder)
        return context.contentResolver.query(document, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: DocumentsContract.getTreeDocumentId(folder)
    }

    fun library(context: Context): Library {
        var unavailable = false
        val clips = Preferences(context).destinations.flatMap { folder ->
            try {
                if (folder == null) mediaFiles(context) else documentFiles(context, folder)
            } catch (error: Exception) {
                unavailable = true
                emptyList()
            }
        }
        return Library(clips.distinctBy { it.uri }.sortedWith(
            compareByDescending<Clip> { it.modified }.thenByDescending { it.name }
        ), unavailable)
    }

    fun export(context: Context, source: Uri, destination: Uri) {
        require(source != destination) { "Выберите другой файл для экспорта" }
        val resolver = context.contentResolver
        val input = checkNotNull(resolver.openInputStream(source)) { "Не удалось открыть исходный WAV" }
        input.use {
            val output = checkNotNull(resolver.openOutputStream(destination, "wt")) { "Не удалось создать копию" }
            output.use { input.copyTo(it) }
        }
    }

    private fun mediaFiles(context: Context): List<Clip> {
        val fields = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.SIZE)
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} = ? AND ${MediaStore.Audio.Media.IS_PENDING} = 0"
        val cursor = checkNotNull(context.contentResolver.query(collection, fields, selection,
            arrayOf(PUBLIC_FOLDER), null)) { "Папка «Музыка» недоступна" }
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val name = it.getString(1) ?: continue
                    if (name.endsWith(".wav", true)) add(Clip(ContentUris.withAppendedId(collection, it.getLong(0)),
                        name, it.getLong(2) * 1000, it.getLong(3)))
                }
            }
        }
    }

    private fun treeDocument(folder: Uri) =
        DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))

    private fun documentFiles(context: Context, folder: Uri): List<Clip> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE)
        val cursor = checkNotNull(context.contentResolver.query(children, fields, null, null, null)) {
            "Выбранная папка недоступна"
        }
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val name = it.getString(1) ?: continue
                    if (name.endsWith(".wav", true)) {
                        add(Clip(DocumentsContract.buildDocumentUriUsingTree(folder, it.getString(0)),
                            name, it.getLong(2), if (it.isNull(3)) -1 else it.getLong(3)))
                    }
                }
            }
        }
    }

    private fun publish(context: Context, file: File, folder: Uri?, fallback: () -> Unit) {
        if (!file.exists()) return
        val receipt = File(file.path + ".target")
        if (folder == null) {
            publishDefault(context, file)
        } else {
            try {
                publishToFolder(context, file, folder, receipt)
            } catch (error: Exception) {
                publishDefault(context, file)
                fallback()
            }
        }
        check(file.delete()) { "Не удалось убрать временный файл" }
        receipt.delete()
    }

    private fun publishToFolder(context: Context, file: File, folder: Uri, receipt: File) {
        if (documentFiles(context, folder).any { it.name == file.name && it.size == file.length() }) return
        val resolver = context.contentResolver
        val previous = receipt.takeIf(File::isFile)?.readText()?.takeIf(String::isNotBlank)?.let(Uri::parse)
        val uri = previous ?: checkNotNull(DocumentsContract.createDocument(resolver, treeDocument(folder), WAV, file.name)) {
            "Не удалось создать WAV в выбранной папке"
        }
        try {
            if (previous == null) receipt.writeText(uri.toString())
            val output = checkNotNull(resolver.openOutputStream(uri, "wt")) { "Не удалось открыть WAV" }
            output.use { wav -> file.inputStream().use { it.copyTo(wav) } }
        } catch (error: Exception) {
            if (runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)) receipt.delete()
            throw error
        }
    }

    @Suppress("DEPRECATION")
    private fun publishDefault(context: Context, file: File) {
        val resolver = context.contentResolver
        val columns = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.IS_PENDING)
        val filter = "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.RELATIVE_PATH} = ?"
        resolver.query(MediaStore.setIncludePending(collection), columns, filter,
            arrayOf(file.name, PUBLIC_FOLDER), null)?.use { entries ->
            while (entries.moveToNext()) {
                if (entries.getInt(1) == 0) return
                resolver.delete(ContentUris.withAppendedId(collection, entries.getLong(0)), null, null)
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Audio.Media.MIME_TYPE, WAV)
            put(MediaStore.Audio.Media.RELATIVE_PATH, PUBLIC_FOLDER)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values)) { "Не удалось создать WAV" }
        try {
            val output = checkNotNull(resolver.openOutputStream(uri)) { "Не удалось открыть WAV" }
            output.use { wav -> file.inputStream().use { it.copyTo(wav) } }
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1) { "Не удалось сохранить WAV" }
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }
}
