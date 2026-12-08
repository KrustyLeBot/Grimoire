package app.grimoire.book

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.grimoire.GrimoireApp
import app.grimoire.data.Ops
import app.grimoire.data.seriesKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One open book. The position (spine item + fraction of it) is kept in memory as pages turn and
 * written when the reader closes, like the manga reader's; the book is marked read at its end.
 */
class BookReaderModel(private val app: GrimoireApp, val id: String, scope: CoroutineScope) {
    private val key = seriesKey(Books.SOURCE, id)

    var epub by mutableStateOf<Epub?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var index by mutableIntStateOf(0)
        private set
    /** Where the chapter being loaded opens, 0..1. */
    var start by mutableFloatStateOf(0f)
        private set
    var fraction by mutableFloatStateOf(0f)
        private set
    /** The id the chapter being loaded opens at (a note, a section), instead of [start]. */
    var anchor: String? = null
        private set
    var paged by mutableStateOf(app.store.data.value.progress[key]?.mode != MODE_SCROLL)
        private set
    var textSize by mutableIntStateOf(app.settings.textSize)
        private set
    var theme by mutableStateOf(BookTheme.of(app.settings.bookTheme))
        private set
    /** Bumped whenever the page must be reloaded (chapter, mode, text size). */
    var generation by mutableIntStateOf(0)
        private set

    val title get() = app.store.data.value.library.firstOrNull { it.key == key }?.title ?: epub?.title.orEmpty()
    /** The section the page reports having reached in the current part (a table-of-contents anchor). */
    var section by mutableStateOf<String?>(null)
        private set
    /** The table-of-contents entry being read, as an index in its list. */
    val tocIndex: Int? get() = epub?.sectionAt(index, section)
    /** Where the reader is, from the chapter down: "Chapitre › Section". */
    val place: String get() = tocIndex?.let { i -> epub?.trail(i)?.joinToString(" › ") { it.title } } ?: "Partie ${index + 1}"
    /** The deepest entry's title, saved as the position's name (history, library). */
    val chapterTitle get() = tocIndex?.let { epub?.toc?.get(it)?.title } ?: "Partie ${index + 1}"

    fun onSection(id: String?) {
        if (id == section) return
        section = id
        save()
    }
    val count get() = epub?.spine?.size ?: 0
    /** Text amount of each part: the progress counts pages rather than parts. */
    private var weights: List<Int> = emptyList()
    /** Whole book, 0..1. */
    val overall get() = when {
        count == 0 -> 0f
        weights.size == count -> Books.overall(weights, index, fraction)
        else -> (index + fraction) / count
    }

    /** Marked read by hand (or by reaching the end): the book counts as finished. */
    val read get() = Books.READ in app.store.data.value.progress[key]?.read.orEmpty()

    fun setRead(read: Boolean) {
        app.store.update(op = if (read) Ops.markRead(key, listOf(Books.READ)) else Ops.markUnread(key, listOf(Books.READ)))
    }

    init {
        scope.launch {
            try {
                val (e, w) = withContext(Dispatchers.IO) { Epub(app.books.file(id)).let { it to it.textWeights() } }
                weights = w
                val last = app.store.data.value.progress[key]?.last
                index = last?.chapter?.toIntOrNull()?.coerceIn(0, e.spine.lastIndex) ?: 0
                start = ((last?.page ?: 0) / 1000f).coerceIn(0f, 1f)
                fraction = start
                epub = e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Livre illisible"
            }
        }
    }

    fun open(i: Int, at: Float = 0f, target: String? = null) {
        if (i !in 0 until count) return
        index = i
        start = at
        anchor = target
        section = target?.takeIf { it in epub?.sectionIds(i).orEmpty() }
        fraction = at
        generation++
        save()
    }

    fun next() = open(index + 1)

    /** The previous chapter opens on its last page, as when turning pages back. */
    fun previous() = open(index - 1, 1f)

    fun openToc(entry: TocEntry) = openPath(entry.path, entry.fragment, always = true)

    /** Where links of the book (a note call…) were followed from, the latest last. */
    private val returns = mutableStateListOf<Pair<Int, Float>>()
    val canReturn get() = returns.isNotEmpty()

    /** A link is about to be followed: the place it leaves is kept to come back to. */
    fun rememberPlace() {
        if (count == 0) return
        returns += index to fraction
        if (returns.size > 50) returns.removeAt(0)
    }

    /** A link of the book clicked in the page, to another part. */
    fun followLink(path: String, fragment: String?) {
        val i = epub?.spine?.indexOf(path) ?: -1
        if (i < 0) return
        rememberPlace()
        open(i, 0f, fragment)
    }

    /** Back to where the last followed link was clicked. */
    fun returnBack() {
        val (i, at) = returns.removeLastOrNull() ?: return
        open(i, at)
    }

    /** A link of the book: its part, at the element it points to. */
    fun openPath(path: String, fragment: String? = null, always: Boolean = false) {
        val i = epub?.spine?.indexOf(path) ?: -1
        if (i >= 0 && (i != index || fragment != null || always)) open(i, 0f, fragment)
    }

    fun onPosition(f: Float) {
        fraction = f.coerceIn(0f, 1f)
        save()
        if (index == count - 1 && fraction >= 0.98f) markRead()
    }

    fun setMode(paged: Boolean) {
        if (paged == this.paged) return
        this.paged = paged
        start = fraction
        anchor = null
        generation++
        app.store.update(op = Ops.setMode(key, if (paged) MODE_PAGES else MODE_SCROLL))
    }

    fun changeTextSize(delta: Int) {
        val size = (textSize + delta).coerceIn(12, 32)
        if (size == textSize) return
        textSize = size
        app.settings.textSize = size
        start = fraction
        anchor = null
        generation++
    }

    fun chooseTheme(t: BookTheme) {
        if (t == theme) return
        theme = t
        app.settings.bookTheme = t.raw
        start = fraction
        anchor = null
        generation++
    }

    private fun markRead() {
        if (Books.READ !in app.store.data.value.progress[key]?.read.orEmpty()) app.store.update(op = Ops.markRead(key, listOf(Books.READ)))
    }

    private fun save() {
        if (count == 0) return
        val whole = if (weights.size == count) (overall * 1000).toInt() else null
        app.store.update(persist = false, op = Ops.bookPosition(key, index, chapterTitle, (fraction * 1000).toInt(), count, whole))
    }

    fun close() {
        epub?.close()
        app.store.flush()
    }

    private companion object {
        const val MODE_PAGES = "pages"
        const val MODE_SCROLL = "scroll"
    }
}
