package app.grimoire.data

import app.grimoire.source.Kind
import app.grimoire.source.SourceConfig
import app.grimoire.source.WebSearch
import app.grimoire.source.isWeb

/**
 * A series in the library. [key] = "source:slug" identifies it everywhere (progress, cache, downloads).
 * A book from a file has the source "files" and its book id as slug (see book/Books), and keeps
 * the ISBNs of its edition so another phone recognises the same book in another file.
 */
data class LibraryItem(
    val source: String,
    val slug: String,
    val title: String,
    val cover: String?,
    val kind: Kind,
    val added: Long,
    val isbns: List<String> = emptyList(),
    /** Where a book's file was downloaded from, to fetch it again on another phone… */
    val link: String? = null,
    /** …and the page it was downloaded from, for when the link expires (captcha, rotating links). */
    val page: String? = null,
    /** A book's file name in the synced `books` folder (older books: `<id>.epub`). */
    val file: String? = null,
    /** The ISBN typed by the user: the lookup uses it instead of the file's. */
    val isbn: String? = null,
    /** An audiobook's description (source "audio"): the same on every device, its file is not. */
    val audio: AudioInfo? = null,
) {
    val key get() = seriesKey(source, slug)
}

fun seriesKey(source: String, slug: String) = "$source:$slug"

/** A chapter of an audiobook: its title and where it starts, in milliseconds. */
data class AudioChapter(val title: String, val start: Long)

/**
 * What is known of an audiobook, synced with the library: Audible's [asin] when there is one,
 * the people, the length (ms) and the chapters, so every device shows them before having the file.
 */
data class AudioInfo(
    val asin: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val duration: Long = 0,
    val chapters: List<AudioChapter> = emptyList(),
    val description: String? = null,
    val series: String? = null,
)

/**
 * Where reading stopped. For a book: [chapter] is the spine index, [page] the position inside it
 * in thousandths, [pages] the number of spine items, [overall] the position in the whole book in
 * thousandths, each part weighing its amount of text (older entries have none).
 */
data class LastRead(val chapter: String, val chapterName: String, val page: Int, val pages: Int, val at: Long, val overall: Int? = null)

/** Reading state of one series: [read] maps a chapter id to when it was marked read. */
data class SeriesProgress(
    val read: Map<String, Long> = emptyMap(),
    val last: LastRead? = null,
    val mode: String? = null,
    /** Pages of chapters started but not finished, by chapter id. */
    val pages: Map<String, Int> = emptyMap(),
)

/** Everything kept in the synced folder. */
data class AppData(
    /** The sources, web searches ([app.grimoire.source.WebSearch]) included. */
    val sources: List<SourceConfig> = emptyList(),
    val library: List<LibraryItem> = emptyList(),
    val progress: Map<String, SeriesProgress> = emptyMap(),
) {
    /** Enabled sources that list series in Grimoire (Découvrir, Recherche). */
    val readable get() = sources.filter { it.enabled && !it.isWeb }

    /** Enabled web searches with a usable address. */
    val webSearches get() = sources.filter { it.enabled && it.isWeb && WebSearch.valid(it.baseUrl) }
}
