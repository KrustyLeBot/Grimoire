package app.grimoire.book

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.grimoire.data.LibraryItem
import app.grimoire.data.Store
import app.grimoire.source.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** A book file just added: what the library needs to show it before the online lookup. */
data class Imported(
    val id: String,
    val title: String,
    val authors: List<String>,
    val language: String?,
    val isbns: List<String>,
    val replaced: Boolean,
    /** Its name in the synced `books` folder. */
    val file: String,
    /** The download link, when the file came from one, and the page that offered it. */
    val link: String? = null,
    val page: String? = null,
    /** The user asked to move the file here, but its original could not be deleted. */
    val originalLeft: Boolean = false,
)

/**
 * The EPUB files, in the synced folder (`Documents/Grimoire/books`): Synchrotron brings them to
 * every device with the library. Each is named after its book ("Titre - Auteur.epub"), the name
 * kept in the library item; books of older versions are `<id>.epub`.
 * A book's id is `isbn-<ISBN-13>`, so the same edition bought or downloaded twice, or on another
 * device, is the same book (another language or edition has its own ISBN, so its own progress);
 * without ISBN it is a hash of the EPUB's own identifier. [import] takes the id of a library book
 * sharing one of the file's ISBNs, when there is one.
 */
class Books(private val context: Context, private val http: Http, private val store: Store) {
    val dir: File get() = File(store.folder, "books").also { it.mkdirs() }
    /** Where versions before the synced folder kept the files. */
    private val legacyDir: File get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "books")
    private val coverDir: File get() = File(context.filesDir, "book-covers").also { it.mkdirs() }
    private val infoDir: File get() = File(context.filesDir, "book-info-2").also { it.mkdirs() }

    private val _present = MutableStateFlow<Set<String>>(emptySet())
    /** Ids of the books whose file is in the folder (it may still be on its way from another device). */
    val present: StateFlow<Set<String>> = _present

    private fun item(id: String): LibraryItem? = store.data.value.library.firstOrNull { it.source == SOURCE && it.slug == id }

    private fun nameOf(item: LibraryItem) = item.file ?: "${item.slug}.epub"

    fun file(id: String) = File(dir, item(id)?.let(::nameOf) ?: "$id.epub")

    /** Looks at the folder again: after a sync, or a change of the library. */
    fun rescan() {
        val names = dir.list()?.toSet().orEmpty()
        _present.value = store.data.value.library.filter { it.source == SOURCE && nameOf(it) in names }.map { it.slug }.toSet()
    }

    /** The cover inside the EPUB, extracted on this device: shown when the internet has none. */
    fun localCover(id: String): String? = File(coverDir, "$id.cover").takeIf { it.exists() }?.let { "file://${it.path}" }

    /** Extracts the EPUB's cover if this device does not have it yet (a file brought by a sync). */
    fun ensureCover(id: String, epub: Epub) {
        if (!File(coverDir, "$id.cover").exists()) saveCover(id, epub)
    }

    private fun saveCover(id: String, epub: Epub) {
        epub.coverPath?.let { path -> epub.open(path)?.use { s -> File(coverDir, "$id.cover").outputStream().use { s.copyTo(it) } } }
    }

    /** Whether [uri] is a file of the folder already (opened from a file manager): nothing to move then. */
    fun isInFolder(uri: Uri): Boolean = pathOf(uri)?.let { File(it).canonicalFile.parentFile == dir.canonicalFile } == true

    suspend fun import(uri: Uri, known: (List<String>) -> String?): Imported = withContext(Dispatchers.IO) {
        val keep = pathOf(uri)?.let(::File)?.takeIf { it.canonicalFile.parentFile == dir.canonicalFile }?.name
        val input = context.contentResolver.openInputStream(uri) ?: throw EpubException("Fichier illisible")
        input.use { store(it, known, keep) }
    }

    /**
     * Deletes the file the book was imported from, once it is safely in the folder. False when
     * the app that gave it does not allow it.
     */
    suspend fun deleteOriginal(uri: Uri, imported: Imported): Boolean = withContext(Dispatchers.IO) {
        val target = File(dir, imported.file)
        val path = pathOf(uri)
        if (path != null && File(path).canonicalFile == target.canonicalFile) return@withContext true
        if (path == null && displayName(uri) == imported.file) return@withContext true // most likely the folder's own file
        runCatching {
            when {
                path != null && File(path).delete() -> true
                uri.scheme == "content" && DocumentsContract.isDocumentUri(context, uri) -> DocumentsContract.deleteDocument(context.contentResolver, uri)
                uri.scheme == "content" -> context.contentResolver.delete(uri, null, null) > 0
                else -> false
            }
        }.getOrDefault(false)
    }

    /**
     * A link to an .epub: shared from a browser, offered by a site in the in-app browser (whose
     * cookies come along, so a logged-in download works), or saved with the book.
     */
    suspend fun download(url: String, headers: Map<String, String>, page: String?, known: (List<String>) -> String?): Imported = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        http.images.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw EpubException("Téléchargement impossible (${r.code}) : le lien a peut-être expiré")
            store(r.body!!.byteStream(), known, null).copy(link = url, page = page)
        }
    }

    fun sizeBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0

    /** Deletes the book's file from the folder, hence from every synced device. */
    fun delete(id: String) {
        file(id).delete()
        File(coverDir, "$id.cover").delete()
        rescan()
    }

    fun info(id: String): BookInfo? = File(infoDir, "$id.json").takeIf { it.exists() }?.let { runCatching { BookInfo.decode(it.readText()) }.getOrNull() }

    fun saveInfo(id: String, info: BookInfo) = File(infoDir, "$id.json").writeText(BookInfo.encode(info))

    fun forgetInfo(id: String) {
        File(infoDir, "$id.json").delete()
    }

    /**
     * The file is written next to its final place under a name Synchrotron ignores, then renamed:
     * a sync never sees half a book. [keep]: the file is already in the folder under that name.
     */
    private fun store(input: InputStream, known: (List<String>) -> String?, keep: String?): Imported {
        val tmp = File(dir, ".import.synctmp-${UUID.randomUUID()}")
        try {
            FileOutputStream(tmp).use { out ->
                input.copyTo(out)
                out.fd.sync()
            }
            val head = tmp.inputStream().use { s -> ByteArray(2).also { s.read(it) } }
            if (head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) throw EpubException("Ce fichier n'est pas un EPUB")
            val imported = Epub(tmp).use { e ->
                val id = known(e.isbns) ?: idOf(e.isbn, e.uniqueId, e.title, e.authors)
                saveCover(id, e)
                val current = item(id)?.let(::nameOf)?.takeIf { File(dir, it).exists() }
                val name = keep ?: current ?: freeName(e.title, e.authors)
                Imported(id, e.title, e.authors, e.language, e.isbns, replaced = current != null, file = name)
            }
            val target = File(dir, imported.file)
            if (!tmp.renameTo(target)) throw EpubException("Impossible d'enregistrer le livre")
            return imported
        } finally {
            tmp.delete()
        }
    }

    private fun freeName(title: String, authors: List<String>): String {
        val base = baseName(title, authors)
        return generateSequence(1) { it + 1 }.map { if (it == 1) "$base.epub" else "$base ($it).epub" }.first { !File(dir, it).exists() }
    }

    /**
     * Files of older versions, in the app's private storage, go to the folder under their book's
     * name. Gives the names to record in the library, by book id.
     */
    fun migrate(): Map<String, String> {
        val old = legacyDir.takeIf { it.isDirectory } ?: return emptyMap()
        val moved = mutableMapOf<String, String>()
        old.listFiles()?.forEach { f ->
            when {
                f.name.endsWith(".cover") -> moveFile(f, File(coverDir, f.name))
                f.name.endsWith(".epub") -> {
                    val id = f.name.removeSuffix(".epub")
                    val item = item(id) ?: return@forEach
                    val authors = runCatching { Epub(f).use { it.authors } }.getOrDefault(emptyList())
                    val name = freeName(item.title, authors)
                    moveFile(f, File(dir, name), viaTemp = true)
                    moved[id] = name
                }
                else -> f.delete()
            }
        }
        if (old.list().isNullOrEmpty()) old.delete()
        return moved
    }

    private fun moveFile(from: File, to: File, viaTemp: Boolean = false) {
        if (from.renameTo(to)) return
        val tmp = if (viaTemp) File(to.parentFile, ".move.synctmp-${UUID.randomUUID()}") else to
        from.copyTo(tmp, overwrite = true)
        if (tmp != to && !tmp.renameTo(to)) {
            tmp.delete()
            return
        }
        from.delete()
    }

    /** The real path behind a file manager's or picker's uri, when it can be known. */
    private fun pathOf(uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        if (uri.scheme != "content") return null
        if (uri.authority == "com.android.externalstorage.documents" && DocumentsContract.isDocumentUri(context, uri)) {
            val docId = DocumentsContract.getDocumentId(uri)
            if (docId.startsWith("primary:")) return File(Environment.getExternalStorageDirectory(), docId.removePrefix("primary:")).path
        }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.startsWith("/") && File(it).exists() } else null
            }
        }.getOrNull()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    companion object {
        /** Library items and progress of books use this as their source. */
        const val SOURCE = "files"
        /** The "chapter" marked read when the whole book is. */
        const val READ = "book"

        fun idOf(isbn: String?, uniqueId: String?, title: String, authors: List<String>): String =
            if (isbn != null) "isbn-$isbn"
            else "id-" + MessageDigest.getInstance("SHA-1").digest((uniqueId ?: "$title|${authors.joinToString()}").toByteArray())
                .joinToString("") { "%02x".format(it) }.take(16)

        fun isbnOf(id: String): String? = id.removePrefix("isbn-").takeIf { id.startsWith("isbn-") }

        /** "Titre - Auteur", without the characters Windows or Android refuse in a file name. */
        fun baseName(title: String, authors: List<String>): String {
            fun clean(s: String) = s.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]+"""), " ").replace(Regex("\\s+"), " ").trim().trim('.', ' ')
            val parts = listOf(clean(title).ifEmpty { "Livre" }) + authors.take(1).map(::clean).filter { it.isNotEmpty() }
            return parts.joinToString(" - ").take(120).trim().trimEnd('.')
        }

        /**
         * Where [fraction] of part [index] is in the whole book, 0..1: each part weighs its amount of
         * text ([Epub.textWeights]), so a long chapter counts for more than a title page.
         */
        fun overall(weights: List<Int>, index: Int, fraction: Float): Float {
            val total = weights.sum()
            if (total <= 0 || index !in weights.indices) return 0f
            val before = weights.take(index).sum()
            return ((before + fraction.coerceIn(0f, 1f) * weights[index]) / total).coerceIn(0f, 1f)
        }

        /** How far into the book a position is, in percent. */
        fun percent(last: app.grimoire.data.LastRead): Int {
            last.overall?.let { return (it / 10).coerceIn(0, 100) }
            val index = last.chapter.toIntOrNull() ?: return 0
            return if (last.pages <= 0) 0 else (((index + last.page / 1000f) / last.pages) * 100).toInt().coerceIn(0, 100)
        }
    }
}
