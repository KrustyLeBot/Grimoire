package app.grimoire

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.app.Application
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import android.content.ActivityNotFoundException
import android.content.Intent
import app.grimoire.source.searchUrl
import app.grimoire.book.BookInfo
import app.grimoire.book.Books
import app.grimoire.book.Epub
import app.grimoire.book.Imported
import app.grimoire.book.Isbn
import app.grimoire.audio.Audible
import app.grimoire.audio.AudibleBook
import app.grimoire.audio.AudibleLogin
import app.grimoire.audio.AudioBooks
import app.grimoire.data.AudioInfo
import app.grimoire.data.LibraryItem
import app.grimoire.data.Codec
import app.grimoire.data.Ops
import app.grimoire.data.SeriesProgress
import app.grimoire.data.seriesKey
import app.grimoire.source.Catalog
import app.grimoire.source.Kind
import app.grimoire.source.ChapterInfo
import app.grimoire.source.Genre
import app.grimoire.source.FilterSpec
import app.grimoire.source.SearchFilters
import app.grimoire.source.SeriesDetails
import app.grimoire.source.SourceConfig
import app.grimoire.source.SourceException
import app.grimoire.suite.SuiteUpdates
import app.grimoire.sync.SkipReason
import app.grimoire.sync.SyncState
import app.grimoire.sync.SynchrotronClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

sealed interface Screen {
    data object Home : Screen
    data class Series(val source: String, val slug: String, val title: String, val cover: String?) : Screen
    data class Reader(val source: String, val slug: String, val chapter: String) : Screen
    data object Sources : Screen
    data class SourceEdit(val id: String) : Screen
    data class Login(val source: String) : Screen
    data object Settings : Screen
    data object History : Screen
    data class Book(val id: String) : Screen
    data class BookReader(val id: String) : Screen
    data class Audiobook(val id: String) : Screen
    data object Player : Screen
    data object Audible : Screen
    data class AudibleLogin(val locale: String) : Screen
}

/** The home screen's destinations: the bottom bar on a phone, the rail on a wide screen. */
enum class Tab(val label: String) { LIBRARY("Bibliothèque"), DISCOVER("Découvrir"), SEARCH("Recherche"), SETTINGS("Paramètres") }

enum class Feed(val label: String) { POPULAR("Populaires"), LATEST("Nouveaux chapitres"), ADDED("Ajouts récents") }

/** The library's shelves, by how a series is read. */

/** En cours = everything not finished, started or not (Jerome merged "Non lus" into it). */
enum class LibraryFilter(val label: String) { READING("En cours"), ALL("Toutes"), DONE("Terminées") }

/** A series page: the details (from the cache first, then the site), and how its loading went. */
data class SeriesView(val details: SeriesDetails? = null, val loading: Boolean = false, val error: String? = null)


private const val LIBRARY_CHECK_MS = 6 * 3_600_000L
private const val LOOKING = "…"
private const val UNKNOWN_BOOK = "Livre inconnu des catalogues en ligne"

/** What the lookup takes from the file: what to search with, and the publisher's summary. */
private data class FileMeta(val title: String, val authors: List<String>, val language: String?, val description: String?)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as GrimoireApp
    val store = app.store
    val data get() = store.data
    val updates = SuiteUpdates(app, app.updater, viewModelScope)

    // ---- navigation ----
    var stack by mutableStateOf(listOf<Screen>(Screen.Home))
        private set
    val screen get() = stack.last()
    var tab by mutableStateOf(Tab.LIBRARY)

    fun open(s: Screen) {
        stack = stack + s
    }

    /**
     * Set by the window: wide enough to show a series next to the home screen. A series picked
     * there then replaces the one shown instead of piling up.
     */
    var listDetail = false

    /** A series' or a book's page: shown next to the home screen on a wide window. */
    private val Screen.isDetail get() = this is Screen.Series || this is Screen.Book || this is Screen.Audiobook

    /** Opens a series' or a book's page; on a wide window it replaces the one shown beside the list. */
    fun openDetail(s: Screen) {
        val shown = stack.size >= 2 && stack.last().isDetail && stack[stack.size - 2] == Screen.Home
        if (listDetail && shown) stack = stack.dropLast(1) + s else open(s)
    }

    /** The series or book shown next to the home screen, on a wide window. */
    val sideScreen: Screen?
        get() = stack.lastOrNull()?.takeIf { it.isDetail && listDetail && stack.size == 2 && stack[0] == Screen.Home }

    /** Whether this library item or listing entry is the one shown beside the list. */
    fun isSide(source: String, slug: String): Boolean = when (val side = sideScreen) {
        is Screen.Series -> side.source == source && side.slug == slug
        is Screen.Book -> source == Books.SOURCE && side.id == slug
        is Screen.Audiobook -> source == AudioBooks.SOURCE && side.id == slug
        else -> false
    }

    // ---- library view ----
    var libraryFilter by mutableStateOf(LibraryFilter.READING)
    /** Library order: by last reading (not started last), or by title. Kept on the device. */
    var librarySortByTitle by mutableStateOf(app.settings.librarySortByTitle)
        private set
    fun toggleLibrarySort() { librarySortByTitle = !librarySortByTitle; app.settings.librarySortByTitle = librarySortByTitle }

    /** Another tab of the home screen: the series or book shown beside the list belonged to the old one. */
    fun selectTab(t: Tab) {
        if (t != tab && sideScreen != null) stack = listOf(Screen.Home)
        tab = t
    }

    /** Back on the home screen goes to Bibliothèque first, then leaves the app. */
    fun back(): Boolean {
        if (stack.size == 1) {
            if (tab == Tab.LIBRARY) return false
            tab = Tab.LIBRARY
            return true
        }
        stack = stack.dropLast(1)
        return true
    }

    // ---- storage & sync ----
    var storageOk by mutableStateOf(store.hasStorageAccess())
        private set
    var syncing by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    private var noticeJob: Job? = null
    private var stopSync: (() -> Unit)? = null

    fun show(text: String) {
        notice = text
        noticeJob?.cancel()
        noticeJob = viewModelScope.launch {
            delay(4_000)
            notice = null
        }
    }

    fun onOpen() {
        val access = store.hasStorageAccess()
        if (access != storageOk) {
            storageOk = access
            store.load() // moves the private files into the folder
        }
        app.books.rescan() // an EPUB may have come in while Grimoire was away
        syncOnOpen()
        updates.checkOnOpen()
        if (System.currentTimeMillis() - app.settings.libraryCheckedAt > LIBRARY_CHECK_MS) refreshLibrary()
    }

    fun onLeave() = store.flush()

    /** Asks Synchrotron for a sync; changes made meanwhile wait and are applied on what it brings. */
    private fun syncOnOpen() {
        if (syncing || !storageOk) return
        stopSync?.invoke()
        stopSync = SynchrotronClient.syncOnOpen(app, store.syncPath) { state ->
            when (state) {
                SyncState.Syncing -> {
                    store.flush()
                    store.setSyncing(true)
                    syncing = true
                }
                is SyncState.Done -> {
                    store.setSyncing(false)
                    syncing = false
                    store.load()
                    app.books.rescan()
                    if (state.changes > 0) show("Bibliothèque synchronisée")
                }
                is SyncState.Failed, SyncState.TimedOut, is SyncState.Skipped -> {
                    val wasSyncing = syncing
                    store.setSyncing(false)
                    syncing = false
                    if (wasSyncing) store.load() // applies what waited
                    when {
                        state is SyncState.Failed -> show("Échec de la synchro")
                        state is SyncState.Skipped && state.reason == SkipReason.NEEDS_SETUP -> show("Termine la configuration dans Synchrotron")
                    }
                }
            }
        }
    }

    override fun onCleared() {
        stopSync?.invoke()
        store.flush()
    }

    // ---- library & history ----

    fun progress(key: String): SeriesProgress = data.value.progress[key] ?: SeriesProgress()

    /** Chapters known for a series (cache), to count the unread ones. */
    fun cachedChapters(source: String, slug: String): List<ChapterInfo> =
        (series[seriesKey(source, slug)]?.details ?: app.cache.load(source, slug))?.chapters.orEmpty()

    fun unread(item: LibraryItem): Int {
        val read = progress(item.key).read
        if (item.source == Books.SOURCE || item.source == AudioBooks.SOURCE) return if (Books.READ in read) 0 else 1
        return cachedChapters(item.source, item.slug).count { !it.locked && it.id !in read }
    }

    /** Readable offline: at least one chapter downloaded. */
    fun availableOffline(source: String, slug: String): Boolean {
        val prefix = app.downloads.done.value
        val k = seriesKey(source, slug.replace('/', '_')) + ":"
        return prefix.any { it.startsWith(k) }
    }

    fun removeFromLibrary(key: String) = store.update(op = Ops.removeFromLibrary(key))

    /**
     * Refreshes the chapter lists of the library, one series after the other, gently: a new
     * chapter makes a finished series "En cours" again. Done on opening every few hours, or by hand.
     */
    var refreshing by mutableStateOf(false)
        private set

    fun refreshLibrary() {
        if (refreshing || !app.online.value) return
        refreshing = true
        viewModelScope.launch {
            try {
                data.value.library.filter { it.source != Books.SOURCE && it.source != AudioBooks.SOURCE }.sortedByDescending { progress(it.key).last?.at ?: it.added }.forEach { item ->
                    loadSeries(item.source, item.slug, force = true).join()
                }
                app.settings.libraryCheckedAt = System.currentTimeMillis()
            } finally {
                refreshing = false
            }
        }
    }

    // ---- series ----
    val series = mutableStateMapOf<String, SeriesView>()

    fun loadSeries(source: String, slug: String, force: Boolean = false): Job {
        val key = seriesKey(source, slug)
        val current = series[key] ?: SeriesView(app.cache.load(source, slug))
        series[key] = current
        if ((current.details != null && !force) || current.loading || !app.online.value) return Job().apply { complete() }
        series[key] = current.copy(loading = true, error = null)
        return viewModelScope.launch {
            series[key] = try {
                val src = app.sources.get(source) ?: throw SourceException("Source introuvable : ajoute-la dans Paramètres › Sources")
                val details = src.details(slug)
                app.cache.save(source, details)
                // The library keeps the title and cover up to date.
                if (data.value.library.any { it.key == key }) {
                    store.update(op = { d -> d.copy(library = d.library.map { if (it.key == key) it.copy(title = details.title, cover = details.cover) else it }) })
                }
                SeriesView(details)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                (series[key] ?: SeriesView()).copy(loading = false, error = describe(e))
            }
        }
    }

    fun inLibrary(source: String, slug: String) = data.value.library.any { it.key == seriesKey(source, slug) }

    fun toggleLibrary(source: String, details: SeriesDetails) {
        val key = seriesKey(source, details.slug)
        store.update(op = if (inLibrary(source, details.slug)) Ops.removeFromLibrary(key) else Ops.addToLibrary(source, details))
    }

    fun markRead(source: String, slug: String, ids: Collection<String>) = store.update(op = Ops.markRead(seriesKey(source, slug), ids))

    fun markUnread(source: String, slug: String, ids: Collection<String>) = store.update(op = Ops.markUnread(seriesKey(source, slug), ids))

    fun resetReading(source: String, slug: String) = store.update(op = Ops.resetReading(seriesKey(source, slug)))

    fun download(source: String, slug: String, chapters: List<ChapterInfo>) {
        app.downloads.enqueue(source, slug, chapters, app.settings.wifiOnlyDownloads)
        show(if (chapters.size == 1) "Téléchargement ajouté" else "${chapters.size} chapitres à télécharger")
    }

    /** The chapter to open with "Lire"/"Continuer": the one in progress, else the first unread. */
    fun nextToRead(source: String, details: SeriesDetails): ChapterInfo? {
        val p = progress(seriesKey(source, details.slug))
        val readable = details.chapters.filterNot { it.locked }.sortedBy { it.number }
        p.last?.let { last -> readable.firstOrNull { it.id == last.chapter && it.id !in p.read }?.let { return it } }
        return readable.firstOrNull { it.id !in p.read } ?: readable.lastOrNull()
    }

    fun read(source: String, details: SeriesDetails, chapter: ChapterInfo) {
        store.update(op = Ops.addToLibrary(source, details))
        open(Screen.Reader(source, details.slug, chapter.id))
    }

    // ---- books (EPUB files) ----

    var importing by mutableStateOf(false)
        private set

    /** The library book sharing one of these ISBNs: the same edition, whatever file it came in. */
    private fun knownBook(isbns: List<String>): String? = data.value.library.firstOrNull { item ->
        item.source == Books.SOURCE && (Books.isbnOf(item.slug) in isbns || item.isbns.any { it in isbns })
    }?.slug

    /** A file opened from outside the folder, waiting for the user to choose: moved into Grimoire, or copied. */
    var pendingImport by mutableStateOf<Uri?>(null)
        private set

    /** An EPUB opened from a file manager, a picker or another app. */
    fun openBookFile(uri: Uri) {
        if (app.books.isInFolder(uri)) importBook(uri, moveOriginal = false) else pendingImport = uri
    }

    fun answerImport(move: Boolean?) {
        val uri = pendingImport ?: return
        pendingImport = null
        if (move != null) importBook(uri, move)
    }

    /** Copies the file into the synced folder; [moveOriginal] then deletes the one it came from. */
    private fun importBook(uri: Uri, moveOriginal: Boolean) = addBook {
        val b = app.books.import(uri, ::knownBook)
        if (moveOriginal && !app.books.deleteOriginal(uri, b)) b.copy(originalLeft = true) else b
    }

    /** Files kept by older versions in the app's storage go to the synced folder (once). */
    private fun migrateBooks() {
        viewModelScope.launch {
            val moved = withContext(Dispatchers.IO) { runCatching { app.books.migrate() }.getOrDefault(emptyMap()) }
            if (moved.isNotEmpty()) store.update(op = Ops.bookFiles(moved))
            app.books.rescan()
        }
    }

    init {
        migrateBooks()
    }

    /** [page]: the web page the download was started from, saved to come back to it. */
    fun downloadBook(url: String, headers: Map<String, String> = emptyMap(), page: String? = null) =
        addBook { app.books.download(url, headers, page, ::knownBook) }

    private fun addBook(load: suspend () -> Imported) {
        importing = true
        viewModelScope.launch {
            try {
                val b = load()
                store.update(op = Ops.addBook(LibraryItem(Books.SOURCE, b.id, b.title, null, Kind.NOVEL, System.currentTimeMillis(), b.isbns, b.link, b.page, b.file)))
                app.books.rescan()
                show(
                    when {
                        b.originalLeft -> "« ${b.title} » rangé dans Grimoire ; le fichier d'origine n'a pas pu être supprimé"
                        b.replaced -> "Fichier de « ${b.title} » remplacé"
                        else -> "« ${b.title} » ajouté à la bibliothèque"
                    },
                )
                open(Screen.Book(b.id))
                describeBook(b.id, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show("Import impossible : ${describe(e)}")
            } finally {
                importing = false
            }
        }
    }

    /** Online description of each book, from the cache or looked up by ISBN. */
    val bookInfo = mutableStateMapOf<String, BookInfo>()
    val bookLookup = mutableStateMapOf<String, String>()

    fun bookInfo(id: String): BookInfo? = bookInfo[id] ?: app.books.info(id)?.also { bookInfo[id] = it }

    fun describeBook(id: String, force: Boolean = false) {
        if ((!force && bookInfo(id) != null) || bookLookup[id] == LOOKING || !app.online.value) return
        val key = seriesKey(Books.SOURCE, id)
        bookLookup[id] = LOOKING
        lookups[id] = viewModelScope.launch {
            bookLookup[id] = try {
                val item = data.value.library.firstOrNull { it.key == key }
                val file = app.books.file(id)
                val meta = if (file.exists()) withContext(Dispatchers.IO) {
                    Epub(file).use {
                        app.books.ensureCover(id, it)
                        FileMeta(it.title, it.authors, it.language, it.description)
                    }
                } else null
                val forced = item?.isbn
                // An ISBN typed by the user is the only one tried: the file's are the ones that failed.
                val isbns = forced?.let(::listOf) ?: (listOfNotNull(Books.isbnOf(id)) + item?.isbns.orEmpty()).distinct()
                val title = if (forced != null) "" else meta?.title ?: item?.title.orEmpty()
                val info = app.lookup.find(isbns, title, meta?.authors.orEmpty(), meta?.language, meta?.description)
                if (info == null) {
                    if (forced != null) "Aucun livre trouvé pour l'ISBN $forced" else UNKNOWN_BOOK
                } else {
                    app.books.saveInfo(id, info)
                    bookInfo[id] = info
                    store.update(op = Ops.describeBook(key, info.title, info.cover, info.isbns))
                    ""
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Infos en ligne indisponibles : ${describe(e)}"
            }
        }
    }

    /** Running lookups: a newly typed ISBN replaces the one in progress. */
    private val lookups = mutableMapOf<String, Job>()

    fun deleteBookFile(id: String) = app.books.delete(id)

    /**
     * The ISBN the user typed, when the catalogues did not find the book (or found another one):
     * kept in the library, so every device uses it. Blank goes back to the file's ISBNs.
     */
    fun setBookIsbn(id: String, raw: String): Boolean {
        val isbn = if (raw.isBlank()) null else Isbn.normalize(raw) ?: return false
        store.update(op = Ops.bookIsbn(seriesKey(Books.SOURCE, id), isbn))
        lookups.remove(id)?.cancel()
        app.books.forgetInfo(id)
        bookInfo.remove(id)
        bookLookup.remove(id)
        describeBook(id, force = true)
        return true
    }

    // ---- audiobooks ----

    /** A book whose file this device does not know yet: the screen asks the user to point to it. */
    var locateFor by mutableStateOf<String?>(null)
        private set

    /** An audio file opened from a file manager, the picker or « + »: added to the library (its file stays where it is). */
    fun importAudio(uri: Uri, forId: String? = null) {
        importing = true
        viewModelScope.launch {
            try {
                val item = app.audio.import(uri, forId)
                val existing = data.value.library.firstOrNull { it.key == item.key }
                if (existing == null) store.update(op = Ops.addAudiobook(item))
                else if (existing.audio?.chapters.isNullOrEmpty() || (existing.audio?.duration ?: 0) <= 0) {
                    // Only what the library lacks comes from the file: the description chosen stays.
                    val a = existing.audio ?: AudioInfo()
                    store.update(op = Ops.addAudiobook(existing.copy(cover = null, audio = a.copy(chapters = a.chapters.ifEmpty { item.audio?.chapters.orEmpty() }, duration = if (a.duration > 0) a.duration else item.audio?.duration ?: 0))))
                }
                if (forId == null) {
                    show(if (existing == null) "« ${item.title} » ajouté à la bibliothèque" else "Fichier de « ${existing.title} » retrouvé")
                    openDetail(Screen.Audiobook(item.slug))
                }
                if (existing == null) describeAudio(item.slug, automatic = true)
                if (forId != null) playAudio(forId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show("Import impossible : ${describe(e)}")
            } finally {
                importing = false
            }
        }
    }

    /** Plays a book: from its file on this device, found in the audiobooks folder, or else asked for. */
    fun playAudio(id: String, start: Long? = null, openPlayer: Boolean = true) {
        viewModelScope.launch {
            val uri = app.audio.uriOf(id) ?: app.audio.item(id)?.let { app.audio.findInFolder(it) }
            if (uri == null) {
                locateFor = id
                return@launch
            }
            app.player.play(id, uri, start)
            if (openPlayer && screen != Screen.Player) open(Screen.Player)
        }
    }

    /** The answer to [locateFor]: the file picked (null: cancelled). */
    fun located(uri: Uri?) {
        val id = locateFor ?: return
        locateFor = null
        if (uri != null) importAudio(uri, forId = id)
    }

    fun askFile(id: String) {
        locateFor = id
    }

    fun forgetAudioFile(id: String) {
        if (app.player.state.value.id == id) app.player.stop()
        app.audio.forget(id)
    }

    /** Deletes the file from this device once listened to: the book, its progress and the other devices' files stay. */
    fun deleteAudioFile(id: String) {
        if (app.player.state.value.id == id) app.player.stop()
        viewModelScope.launch {
            show(if (app.audio.deleteFile(id)) "Fichier supprimé de cet appareil" else "Le fichier n'a pas pu être supprimé")
        }
    }

    fun removeAudiobook(id: String) {
        if (app.player.state.value.id == id) app.player.stop()
        removeFromLibrary(seriesKey(AudioBooks.SOURCE, id))
        app.audio.delete(id)
        back()
    }

    /** Audible's catalogue, to describe a book: searched with what the user typed. */
    val audioLookup = mutableStateMapOf<String, String>()

    suspend fun searchAudible(query: String): List<AudibleBook> = Audible.search(query, Audible.locale(app.audible.account.value?.locale))

    /**
     * Describes a book from Audible's catalogue: by its ASIN, or the first result for its title
     * and author when it is clearly the same book ([automatic]: right after the import).
     */
    fun describeAudio(id: String, automatic: Boolean = false) {
        if (!app.online.value) return
        val item = app.audio.item(id) ?: return
        audioLookup[id] = LOOKING
        viewModelScope.launch {
            audioLookup[id] = try {
                val locale = Audible.locale(app.audible.account.value?.locale)
                val found = item.audio?.asin?.let { Audible.product(it, locale) }
                    ?: Audible.search("${item.title} ${item.audio?.authors?.firstOrNull().orEmpty()}", locale)
                        .firstOrNull { sameTitle(it.title, item.title) }
                if (found != null) {
                    applyAudible(id, found)
                    ""
                } else if (automatic) "" else "Pas trouvé sur Audible"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Audible injoignable : ${describe(e)}"
            }
        }
    }

    private fun sameTitle(a: String, b: String): Boolean {
        fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("[^a-z0-9]"), "")
        val x = norm(a)
        val y = norm(b)
        return x.isNotEmpty() && y.isNotEmpty() && (x.contains(y) || y.contains(x))
    }

    /** What the user picked in Audible's catalogue becomes the book's description, on every device. */
    fun applyAudible(id: String, book: AudibleBook) {
        val item = app.audio.item(id) ?: return
        val a = item.audio ?: AudioInfo()
        store.update(
            op = Ops.addAudiobook(
                item.copy(
                    title = book.title, cover = book.cover,
                    audio = a.copy(
                        asin = book.asin, authors = book.authors.ifEmpty { a.authors }, narrators = book.narrators.ifEmpty { a.narrators },
                        duration = if (a.duration > 0) a.duration else book.minutes * 60_000L,
                        description = book.description ?: a.description, series = book.series ?: a.series,
                    ),
                ),
            ),
        )
    }

    // ---- Audible account ----

    var audibleLogin by mutableStateOf<AudibleLogin?>(null)
        private set
    var audibleBooks by mutableStateOf<List<AudibleBook>>(emptyList())
        private set
    var audibleLoading by mutableStateOf(false)
        private set
    var audibleError by mutableStateOf<String?>(null)
        private set

    fun startAudibleLogin(localeCode: String) {
        audibleLogin = Audible.startLogin(Audible.locale(localeCode))
        open(Screen.AudibleLogin(localeCode))
    }

    /** Amazon sent back to its landing page with the code: this device is registered. */
    fun finishAudibleLogin(code: String) {
        val login = audibleLogin ?: return
        audibleLogin = null
        back()
        audibleLoading = true
        viewModelScope.launch {
            try {
                app.audible.signedIn(Audible.register(login, code))
                show("Compte Audible connecté")
                loadAudible()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                audibleError = "Connexion impossible : ${describe(e)}"
                audibleLoading = false
            }
        }
    }

    fun loadAudible() {
        if (audibleBooks.isEmpty()) audibleBooks = app.audible.cachedLibrary()
        if (app.audible.account.value == null || !app.online.value) return
        audibleLoading = true
        audibleError = null
        viewModelScope.launch {
            try {
                audibleBooks = app.audible.library()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                audibleError = describe(e)
            } finally {
                audibleLoading = false
            }
        }
    }

    fun signOutAudible() {
        viewModelScope.launch {
            app.audible.signOut()
            audibleBooks = emptyList()
        }
    }

    // ---- web searches ----

    /** A web search (or a book's download page) opens in the phone's browser, with its accounts. */
    fun openInBrowser(url: String) {
        try {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            show("Aucun navigateur pour ouvrir $url")
        }
    }

    fun searchWeb(source: SourceConfig, query: String) = openInBrowser(source.searchUrl(query))

    fun removeBook(id: String) {
        removeFromLibrary(seriesKey(Books.SOURCE, id))
        app.books.delete(id)
        back()
    }

    // ---- discover & search ----

    /** Enabled sources, or the one picked. */
    private fun sourcesFor(source: String?) = source?.let { listOf(it) } ?: app.sources.enabled().map { it.config.id }

    var feed by mutableStateOf(Feed.POPULAR)
        private set
    /** Null: every enabled source. */
    var discoverSource by mutableStateOf<String?>(null)
        private set
    /** A genre picked in Découvrir: the list is then that genre's, from the sources that have it. */
    var genre by mutableStateOf<Genre?>(null)
        private set
    /** Source id → its genres, read once from the site. */
    var genres by mutableStateOf<Map<String, List<Genre>>>(emptyMap())
        private set
    var loadingGenres by mutableStateOf(false)
        private set

    val discover = Lister(viewModelScope, app.sources::get, ::describe) { src, page ->
        val g = genre
        when {
            g != null -> src.genre(g.id, page)
            feed == Feed.LATEST -> src.latest(page)
            feed == Feed.ADDED -> src.added(page)
            else -> src.popular(page)
        }
    }

    fun discover(feed: Feed = this.feed, source: String? = discoverSource, genre: Genre? = this.genre) {
        this.feed = feed
        discoverSource = source
        this.genre = genre
        val ids = sourcesFor(source)
        discover.reset(if (genre == null) ids else ids.filter { id -> genres[id].orEmpty().any { it.id == genre.id } })
    }

    /** The genres of the enabled sources not asked yet; a site that fails only hides its genres. */
    fun loadGenres() {
        if (loadingGenres) return
        val missing = app.sources.enabled().filter { it.config.id !in genres }
        if (missing.isEmpty()) return
        loadingGenres = true
        viewModelScope.launch {
            missing.forEach { s ->
                try {
                    genres = genres + (s.config.id to s.genres())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            loadingGenres = false
        }
    }

    /** Genres offered for the sources in scope (one picked, or all), by name. */
    fun genresInScope(): List<Genre> =
        sourcesFor(discoverSource).flatMap { genres[it].orEmpty() }.distinctBy { it.id }.sortedBy { it.name.lowercase() }

    var query by mutableStateOf("")
        private set
    var searchSource by mutableStateOf<String?>(null)
        private set
    /** Recherche › Filtres: given to the sources whose site has them. */
    var filters by mutableStateOf(SearchFilters())
        private set
    /** Source id → what its search can filter on (null: nothing), read once from the site. */
    var filterSpecs by mutableStateOf<Map<String, FilterSpec?>>(emptyMap())
        private set
    var loadingFilters by mutableStateOf(false)
        private set
    val search = Lister(viewModelScope, app.sources::get, ::describe) { src, page ->
        src.search(query, page, if (filterSpecs[src.config.id] != null) filters else SearchFilters())
    }

    /** A search runs on the text, the filters, or both. */
    val searching get() = query.isNotBlank() || filters.active

    fun search(query: String = this.query, source: String? = searchSource, filters: SearchFilters = this.filters) {
        this.query = query.trim()
        searchSource = source
        this.filters = filters
        // Filters alone list a site's catalogue: only the sources that understand them.
        val ids = sourcesFor(source).filter { this.query.isNotBlank() || filterSpecs[it] != null }
        if (!searching) search.clear() else search.reset(ids)
    }

    /** The filters of the enabled sources not asked yet; a site that fails offers none. */
    fun loadFilters() {
        if (loadingFilters || !app.online.value) return
        val missing = app.sources.enabled().filter { it.config.id !in filterSpecs }
        if (missing.isEmpty()) return
        loadingFilters = true
        viewModelScope.launch {
            missing.forEach { s ->
                val spec = try {
                    s.filters()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                filterSpecs = filterSpecs + (s.config.id to spec)
            }
            loadingFilters = false
        }
    }

    /** The filters offered for the sources in scope (one picked, or all), merged. */
    fun filtersInScope(): FilterSpec {
        val specs = sourcesFor(searchSource).mapNotNull { filterSpecs[it] }
        return FilterSpec(
            types = specs.flatMap { it.types }.distinctBy { it.id },
            sorts = specs.flatMap { it.sorts }.distinctBy { it.id },
            statuses = specs.flatMap { it.statuses }.distinctBy { it.id },
            genres = specs.flatMap { it.genres }.distinct(),
            chapters = specs.any { it.chapters },
        )
    }

    // ---- sources ----

    fun addSource(typeId: String): String {
        val type = Catalog.type(typeId) ?: return ""
        val id = Codec.newId(type.id, data.value.sources.map { it.id }.toSet())
        store.update(op = Ops.saveSource(SourceConfig(id, type.id, type.name, type.defaultBaseUrl, options = type.options.associate { it.key to it.default.toString() })))
        return id
    }

    fun saveSource(config: SourceConfig) {
        store.update(op = Ops.saveSource(config))
        // A new address or option: lists made with the old one are reloaded.
        discover.clear()
        filterSpecs = filterSpecs - config.id
        if (searching) search()
    }

    fun removeSource(id: String) {
        store.update(op = Ops.removeSource(id))
        back()
    }

    var testResult by mutableStateOf<String?>(null)
        private set

    fun testSource(id: String) {
        testResult = "Test en cours…"
        viewModelScope.launch {
            testResult = try {
                val src = app.sources.get(id) ?: throw SourceException("Source introuvable")
                val n = src.latest(1).items.size
                "OK : $n séries récentes trouvées"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Échec : ${describe(e)}"
            }
        }
    }

    fun clearTest() {
        testResult = null
    }

    fun describe(e: Exception): String = when (e) {
        is SourceException -> e.message ?: "Erreur de la source"
        is java.net.UnknownHostException -> "Site injoignable : pas de connexion, ou l'adresse de la source a changé"
        is java.net.SocketTimeoutException, is java.net.ConnectException -> "Le site ne répond pas"
        else -> e.message ?: e.javaClass.simpleName
    }

    fun refreshStorage() {
        storageOk = store.hasStorageAccess()
    }
}
