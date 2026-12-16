package app.grimoire.data

import app.grimoire.source.ChapterInfo
import app.grimoire.source.SeriesDetails
import app.grimoire.source.SourceConfig

/** The changes the app makes, as pure functions of the state (queued as such during a sync). */
object Ops {
    fun addToLibrary(source: String, details: SeriesDetails, now: Long = System.currentTimeMillis()): (AppData) -> AppData = { d ->
        val key = seriesKey(source, details.slug)
        if (d.library.any { it.key == key }) d
        else d.copy(library = d.library + LibraryItem(source, details.slug, details.title, details.cover, details.kind, now))
    }

    /** A book from a file; an existing entry gets the ISBNs it lacked and the new file's name. */
    fun addBook(item: LibraryItem): (AppData) -> AppData = { d ->
        val existing = d.library.firstOrNull { it.key == item.key }
        if (existing == null) d.copy(library = d.library + item)
        else d.copy(library = d.library.map {
            if (it.key == item.key) it.copy(
                isbns = (it.isbns + item.isbns).distinct(), link = item.link ?: it.link, page = item.page ?: it.page,
                file = item.file ?: it.file,
            ) else it
        })
    }

    /** Books whose file got a name in the synced folder (files of older versions moved there). */
    fun bookFiles(names: Map<String, String>): (AppData) -> AppData = { d ->
        d.copy(library = d.library.map { i -> names[i.slug]?.takeIf { i.source == "files" }?.let { i.copy(file = it) } ?: i })
    }

    /** The ISBN the user typed for a book (null: back to the file's). */
    fun bookIsbn(key: String, isbn: String?): (AppData) -> AppData = { d ->
        d.copy(library = d.library.map { if (it.key == key) it.copy(isbn = isbn) else it })
    }

    /** What the online lookup found: title and cover shown on every phone. */
    fun describeBook(key: String, title: String, cover: String?, isbns: List<String>): (AppData) -> AppData = { d ->
        d.copy(library = d.library.map {
            if (it.key == key) it.copy(title = title, cover = cover ?: it.cover, isbns = (it.isbns + isbns).distinct()) else it
        })
    }

    fun bookPosition(key: String, index: Int, title: String, permille: Int, count: Int, overall: Int? = null, now: Long = System.currentTimeMillis()): (AppData) -> AppData = { d ->
        d.withProgress(key) { it.copy(last = LastRead(index.toString(), title, permille, count, now, overall)) }
    }

    /** An audiobook: a new one, or what is known of one already there (its id, its progress kept). */
    fun addAudiobook(item: LibraryItem): (AppData) -> AppData = { d ->
        if (d.library.none { it.key == item.key }) d.copy(library = d.library + item)
        else d.copy(library = d.library.map { if (it.key == item.key) merge(it, item) else it })
    }

    private fun merge(old: LibraryItem, new: LibraryItem): LibraryItem {
        val a = old.audio ?: AudioInfo()
        val b = new.audio ?: AudioInfo()
        return old.copy(
            title = new.title.ifBlank { old.title }, cover = new.cover ?: old.cover,
            audio = AudioInfo(
                asin = b.asin ?: a.asin,
                authors = b.authors.ifEmpty { a.authors }, narrators = b.narrators.ifEmpty { a.narrators },
                duration = if (b.duration > 0) b.duration else a.duration,
                chapters = b.chapters.ifEmpty { a.chapters },
                description = b.description ?: a.description, series = b.series ?: a.series,
            ),
        )
    }

    /** Where listening stopped: [chapter] index, position and length in seconds, and in thousandths of the book. */
    fun audioPosition(key: String, chapter: Int, chapterTitle: String, position: Int, duration: Int, now: Long = System.currentTimeMillis()): (AppData) -> AppData = { d ->
        val permille = if (duration > 0) (position * 1000L / duration).toInt().coerceIn(0, 1000) else 0
        d.withProgress(key) { it.copy(last = LastRead(chapter.toString(), chapterTitle, position, duration, now, permille)) }
    }

    fun removeFromLibrary(key: String): (AppData) -> AppData = { d -> d.copy(library = d.library.filterNot { it.key == key }) }

    private fun AppData.withProgress(key: String, change: (SeriesProgress) -> SeriesProgress) =
        copy(progress = progress + (key to change(progress[key] ?: SeriesProgress())))

    /** Where the reader is: remembered per chapter, and as the series' last read. */
    fun position(key: String, chapter: ChapterInfo, page: Int, pages: Int, now: Long = System.currentTimeMillis()): (AppData) -> AppData = { d ->
        d.withProgress(key) { p ->
            p.copy(
                last = LastRead(chapter.id, chapter.name, page, pages, now),
                pages = if (chapter.id in p.read) p.pages - chapter.id else p.pages + (chapter.id to page),
            )
        }
    }

    fun markRead(key: String, chapterIds: Collection<String>, now: Long = System.currentTimeMillis()): (AppData) -> AppData = { d ->
        d.withProgress(key) { p -> p.copy(read = p.read + chapterIds.filterNot { it in p.read }.associateWith { now }, pages = p.pages - chapterIds.toSet()) }
    }

    fun markUnread(key: String, chapterIds: Collection<String>): (AppData) -> AppData = { d ->
        d.withProgress(key) { p -> p.copy(read = p.read - chapterIds.toSet()) }
    }

    /** Back to « not started »: no read marks, no position; the reading mode stays. */
    fun resetReading(key: String): (AppData) -> AppData = { d ->
        d.withProgress(key) { p -> p.copy(read = emptyMap(), last = null, pages = emptyMap()) }
    }

    fun setMode(key: String, mode: String): (AppData) -> AppData = { d -> d.withProgress(key) { it.copy(mode = mode) } }

    fun saveSource(config: SourceConfig): (AppData) -> AppData = { d ->
        d.copy(sources = if (d.sources.any { it.id == config.id }) d.sources.map { if (it.id == config.id) config else it } else d.sources + config)
    }

    fun removeSource(id: String): (AppData) -> AppData = { d -> d.copy(sources = d.sources.filterNot { it.id == id }) }
}
