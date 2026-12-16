package app.grimoire.audio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.grimoire.book.Books
import app.grimoire.data.AudioInfo
import app.grimoire.data.LibraryItem
import app.grimoire.data.Store
import app.grimoire.source.Kind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Audiobooks: in the synced library (source [SOURCE]), but their files are not synced. Each
 * device remembers where it has each book's file ([located], private), in the audiobooks
 * folder or anywhere the user pointed to; the position is synced like a book's.
 */
class AudioBooks(private val context: Context, private val store: Store) {
    private val pathsFile get() = File(context.filesDir, "audio-paths.json")
    private val coverDir get() = File(context.filesDir, "audio-covers").also { it.mkdirs() }
    private val prefs = context.getSharedPreferences("audio", Context.MODE_PRIVATE)

    private val _located = MutableStateFlow(loadPaths())
    /** Book id → the uri of its file on this device. */
    val located: StateFlow<Map<String, String>> = _located

    /** Where Audible downloads go, and where a missing file is looked for first (this device only). */
    var folder: File
        get() = prefs.getString("folder", null)?.let(::File) ?: defaultFolder()
        set(v) = prefs.edit().putString("folder", v.path).apply()

    private fun defaultFolder(): File =
        if (Build.VERSION.SDK_INT >= 29) Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_AUDIOBOOKS)
        else File(Environment.getExternalStorageDirectory(), "Audiobooks")

    /** Speed of playback, and the jumps backward / forward in seconds (this device). */
    var speed: Float
        get() = prefs.getFloat("speed", 1f)
        set(v) = prefs.edit().putFloat("speed", v).apply()

    fun item(id: String): LibraryItem? = store.data.value.library.firstOrNull { it.source == SOURCE && it.slug == id }

    // ---- where the files are ----

    private fun loadPaths(): Map<String, String> = runCatching {
        val o = JSONObject(pathsFile.readText())
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    private fun savePaths(map: Map<String, String>) {
        _located.value = map
        val tmp = File(pathsFile.path + ".tmp")
        tmp.writeText(JSONObject(map as Map<*, *>).toString())
        tmp.renameTo(pathsFile)
    }

    fun remember(id: String, uri: Uri) = savePaths(_located.value + (id to uri.toString()))

    fun forget(id: String) = savePaths(_located.value - id)

    /** The file of [id] on this device, if it is still there. */
    fun uriOf(id: String): Uri? = _located.value[id]?.let(Uri::parse)?.takeIf(::readable)

    fun readable(uri: Uri): Boolean = when (uri.scheme) {
        "file" -> uri.path?.let { File(it).canFind() } == true
        else -> runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.close() != null }.getOrDefault(false)
    }

    private fun File.canFind() = exists() && canRead()

    /**
     * Looks for the file of [item] in the audiobooks folder: a file named after the book (as
     * downloads are), or one whose tags carry its ASIN. Found, it is remembered.
     */
    suspend fun findInFolder(item: LibraryItem): Uri? = withContext(Dispatchers.IO) {
        val files = folder.walkTopDown().maxDepth(3).filter { it.isFile && it.extension.lowercase() in EXTENSIONS }.toList()
        val name = baseName(item)
        val byName = files.firstOrNull { it.nameWithoutExtension.equals(name, ignoreCase = true) }
        val asin = item.audio?.asin
        val found = byName ?: files.firstOrNull { f ->
            runCatching {
                val tags = tags(Uri.fromFile(f), f.name)
                (asin != null && tags.asin == asin) || idOf(tags, f.nameWithoutExtension) == item.slug
            }.getOrDefault(false)
        }
        found?.let { Uri.fromFile(it) }?.also { remember(item.slug, it) }
    }

    // ---- reading a file ----

    fun open(uri: Uri): Seekable = when (uri.scheme) {
        "file" -> FileSeekable(RandomAccessFile(uri.path!!, "r"))
        else -> {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("Fichier illisible")
            val input = FileInputStream(pfd.fileDescriptor)
            ChannelSeekable(input.channel) { input.close(); pfd.close() }
        }
    }

    fun tags(uri: Uri, name: String?): AudioTags = open(uri).use { src ->
        val head = src.read(0, minOf(12L, src.size).toInt())
        when {
            head.size >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> Mp4(src).tags()
            head.size >= 3 && String(head, 0, 3, Charsets.ISO_8859_1) == "ID3" -> Id3.read(src)
            else -> AudioTags()
        }.let { t -> if (t.title.isNullOrBlank()) t.copy(title = name?.substringBeforeLast('.')) else t }
    }

    fun displayName(uri: Uri): String? = if (uri.scheme == "file") uri.lastPathSegment else runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /**
     * Adds the file at [uri] to the library: read from its tags (title, people, chapters, cover),
     * as the same book when it has the same id or ASIN as one already there. Returns its item.
     */
    suspend fun import(picked: Uri, forId: String? = null): LibraryItem = withContext(Dispatchers.IO) {
        // A file of the phone's storage is kept by its path (all files access): it outlives the picker's permission.
        val uri = realFile(picked)?.let { Uri.fromFile(it) } ?: picked
        if (uri.scheme == "content") {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        val name = displayName(uri)
        val tags = tags(uri, name)
        val library = store.data.value.library.filter { it.source == SOURCE }
        val id = forId
            ?: tags.asin?.let { a -> library.firstOrNull { it.audio?.asin == a }?.slug }
            ?: idOf(tags, name?.substringBeforeLast('.'))
        tags.cover?.let { File(coverDir, "$id.jpg").writeBytes(it) }
        remember(id, uri)
        LibraryItem(
            source = SOURCE, slug = id, title = tags.title ?: "Livre audio", cover = null, kind = Kind.AUDIOBOOK,
            added = System.currentTimeMillis(),
            audio = AudioInfo(
                asin = tags.asin, authors = tags.authors, narrators = tags.narrators, duration = tags.duration,
                chapters = tags.chapters, description = tags.description,
            ),
        )
    }

    private fun realFile(uri: Uri): File? {
        val path = when {
            uri.scheme == "file" -> uri.path
            uri.scheme == "content" && uri.authority == "com.android.externalstorage.documents" ->
                runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()?.takeIf { it.startsWith("primary:") }
                    ?.let { File(Environment.getExternalStorageDirectory(), it.removePrefix("primary:")).path }
            uri.scheme == "content" -> runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            else -> null
        }
        return path?.let(::File)?.takeIf { it.isFile && it.canRead() }
    }

    fun localCover(id: String): String? = File(coverDir, "$id.jpg").takeIf { it.exists() }?.let { "file://${it.path}" }

    fun saveCover(id: String, bytes: ByteArray) = File(coverDir, "$id.jpg").writeBytes(bytes)

    /** The name a downloaded file gets: "Titre - Auteur". */
    fun baseName(item: LibraryItem) = Books.baseName(item.title, item.audio?.authors.orEmpty())

    /** Deletes the book's file from this device (the other devices keep theirs), then forgets it. */
    suspend fun deleteFile(id: String): Boolean = withContext(Dispatchers.IO) {
        val uri = _located.value[id]?.let(Uri::parse) ?: return@withContext false
        val gone = when (uri.scheme) {
            "file" -> uri.path?.let { File(it).let { f -> !f.exists() || f.delete() } } == true
            else -> runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false) ||
                runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
        }
        if (gone) forget(id)
        gone
    }

    fun delete(id: String) {
        forget(id)
        File(coverDir, "$id.jpg").delete()
    }

    companion object {
        const val SOURCE = "audio"
        /** Marked in `read` once the book is listened to the end. */
        const val READ = "book"
        val EXTENSIONS = setOf("m4b", "m4a", "mp4", "mp3", "aac", "ogg", "opus", "flac", "wav")
        val MIME_TYPES = arrayOf("audio/*", "video/mp4", "application/octet-stream")

        /** "asin-…" for an Audible book (the same on every device), else a hash of title and author. */
        fun idOf(tags: AudioTags, fallbackTitle: String?): String {
            tags.asin?.let { return "asin-$it" }
            val key = "${(tags.title ?: fallbackTitle).orEmpty().lowercase().trim()}|${tags.authors.firstOrNull().orEmpty().lowercase().trim()}"
            return "a-" + MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
        }

        /** "1 h 05", "42 min". */
        fun duration(ms: Long): String {
            val minutes = ms / 60_000
            return if (minutes >= 60) "${minutes / 60} h %02d".format(minutes % 60) else "$minutes min"
        }

        /** "1:02:03" or "02:03". */
        fun clock(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
        }

        /** The chapter [position] is in (index), from the chapters' starts. */
        fun chapterAt(chapters: List<app.grimoire.data.AudioChapter>, position: Long): Int =
            chapters.indexOfLast { it.start <= position }.coerceAtLeast(0)
    }
}
