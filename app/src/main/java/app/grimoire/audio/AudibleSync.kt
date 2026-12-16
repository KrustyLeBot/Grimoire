package app.grimoire.audio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.grimoire.GrimoireApp
import app.grimoire.R
import app.grimoire.book.Books
import app.grimoire.data.AudioInfo
import app.grimoire.data.LibraryItem
import app.grimoire.data.Ops
import app.grimoire.source.Kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** A download from Audible: how far it is (0–1), what it is doing, or why it failed. */
data class AudibleDownload(val progress: Float = 0f, val step: String = "En attente", val error: String? = null, val done: Boolean = false)

/**
 * The Audible account of this device (kept in its private storage, never synced), its library
 * (cached), and the downloads of its books into the audiobooks folder as plain .m4b files.
 */
class AudibleSync(private val context: Context) {
    private val accountFile get() = File(context.filesDir, "audible.json")
    private val libraryFile get() = File(context.filesDir, "audible-library.json")

    private val _account = MutableStateFlow(runCatching { AudibleAccount.decode(accountFile.readText()) }.getOrNull())
    val account: StateFlow<AudibleAccount?> = _account

    private val _downloads = MutableStateFlow<Map<String, AudibleDownload>>(emptyMap())
    val downloads: StateFlow<Map<String, AudibleDownload>> = _downloads

    fun signedIn(account: AudibleAccount) {
        accountFile.writeText(account.encode())
        _account.value = account
    }

    suspend fun signOut() {
        _account.value?.let { Audible.deregister(it) }
        accountFile.delete()
        libraryFile.delete()
        _account.value = null
    }

    fun cachedLibrary(): List<AudibleBook> = runCatching {
        Audible.products(JSONArray(libraryFile.readText()))
    }.getOrDefault(emptyList())

    suspend fun library(): List<AudibleBook> {
        val account = _account.value ?: return emptyList()
        val books = Audible.library(account)
        withContext(Dispatchers.IO) { libraryFile.writeText(JSONArray(books.map(::encode)).toString()) }
        return books
    }

    fun download(book: AudibleBook) {
        _downloads.value = _downloads.value + (book.asin to AudibleDownload())
        val request = OneTimeWorkRequestBuilder<AudibleWorker>().setInputData(workDataOf("book" to encode(book).toString())).build()
        WorkManager.getInstance(context).enqueueUniqueWork("audible-${book.asin}", ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(asin: String) {
        WorkManager.getInstance(context).cancelUniqueWork("audible-$asin")
        _downloads.value = _downloads.value - asin
    }

    internal fun report(asin: String, d: AudibleDownload?) {
        _downloads.value = if (d == null) _downloads.value - asin else _downloads.value + (asin to d)
    }

    companion object {
        /** In the shape of the catalogue's answers, so [Audible.book] reads it back. */
        fun encode(b: AudibleBook): JSONObject = JSONObject()
            .put("asin", b.asin).put("title", b.title).put("subtitle", b.subtitle)
            .put("authors", JSONArray(b.authors.map { JSONObject().put("name", it) }))
            .put("narrators", JSONArray(b.narrators.map { JSONObject().put("name", it) }))
            .put("runtime_length_min", b.minutes)
            .put("product_images", JSONObject().apply { b.cover?.let { put("500", it) } })
            .put("publisher_summary", b.description.orEmpty())
            .put("language", b.language)
            .put("is_ayce", b.temporary)
            .apply { b.until?.let { put("customer_rights", JSONObject().put("is_consumable_until", it)) } }
            .apply { b.series?.let { put("series", JSONArray().put(JSONObject().put("title", it))) } }
    }
}

/** Downloads one Audible book: license, file, decryption, then it joins the library. */
class AudibleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app get() = applicationContext as GrimoireApp

    override suspend fun doWork(): Result {
        val book = Audible.book(JSONObject(inputData.getString("book") ?: return Result.failure()))
        val sync = app.audible
        val account = sync.account.value ?: return Result.failure()
        var part: File? = null
        fun report(p: Float, step: String) = sync.report(book.asin, AudibleDownload(p, step))
        return try {
            notify(book.title, 0f)
            report(0f, "Licence…")
            val license = Audible.license(account, book.asin)
            val folder = app.audio.folder.also { it.mkdirs() }
            if (!folder.isDirectory) throw IllegalStateException("Dossier ${folder.path} inaccessible : autorise l'accès aux fichiers")
            val name = Books.baseName(book.title, book.authors)
            val target = free(folder, name)
            val tmp = File(folder, ".${target.nameWithoutExtension}.aaxc.part").also { part = it }
            withContext(Dispatchers.IO) {
                Audible.download(license.url, tmp) { got, total ->
                    val p = if (total > 0) got.toFloat() / total * 0.85f else 0f
                    report(p, "Téléchargement · ${got / 1_000_000} / ${if (total > 0) total / 1_000_000 else "?"} Mo")
                }
            }
            notify(book.title, 0.85f)
            val tags = withContext(Dispatchers.IO) {
                FileSeekable(RandomAccessFile(tmp, "rw")).use { src ->
                    val mp4 = Mp4(src)
                    if (license.key != null && license.iv != null) {
                        report(0.85f, "Déchiffrement…")
                        mp4.decryptAaxc(license.key, license.iv) { report(0.85f + it * 0.15f, "Déchiffrement…") }
                    } else mp4.ordinaryBrand()
                    mp4.tags()
                }
            }
            if (!tmp.renameTo(target)) throw IllegalStateException("Écriture impossible dans ${folder.path}")
            part = null
            val existing = app.store.data.value.library.firstOrNull { it.source == AudioBooks.SOURCE && it.audio?.asin == book.asin }
            val id = existing?.slug ?: "asin-${book.asin}"
            tags.cover?.let { app.audio.saveCover(id, it) }
            val item = LibraryItem(
                source = AudioBooks.SOURCE, slug = id, title = book.title, cover = book.cover, kind = Kind.AUDIOBOOK,
                added = System.currentTimeMillis(),
                audio = AudioInfo(
                    asin = book.asin, authors = book.authors, narrators = book.narrators,
                    duration = license.duration.takeIf { it > 0 } ?: tags.duration,
                    chapters = license.chapters.ifEmpty { tags.chapters },
                    // The library can leave the summary out: the public catalogue has it.
                    description = book.description ?: Audible.product(book.asin, Audible.locale(account.locale))?.description,
                    series = book.series,
                ),
            )
            withContext(Dispatchers.Main) {
                app.store.update(op = Ops.addAudiobook(item))
                app.audio.remember(id, Uri.fromFile(target))
            }
            sync.report(book.asin, AudibleDownload(1f, "Téléchargé", done = true))
            Result.success()
        } catch (e: CancellationException) {
            part?.delete()
            sync.report(book.asin, null)
            throw e
        } catch (e: Exception) {
            part?.delete()
            sync.report(book.asin, AudibleDownload(error = e.message ?: e.javaClass.simpleName, step = "Échec"))
            Result.failure()
        }
    }

    private fun free(folder: File, base: String): File {
        var f = File(folder, "$base.m4b")
        var n = 2
        while (f.exists()) f = File(folder, "$base ($n).m4b").also { n++ }
        return f
    }

    private suspend fun notify(name: String, progress: Float) {
        try {
            setForeground(foreground(name, progress))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun foreground(name: String, progress: Float): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Téléchargements", NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_grimoire)
            .setContentTitle("Audible")
            .setContentText(name)
            .setProgress(100, (progress * 100).toInt(), progress == 0f)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val CHANNEL = "downloads"
        const val NOTIFICATION_ID = 8
    }
}
