package app.grimoire.source

/** How chapters of a series are best read: the reader's default mode follows it. */
enum class Kind(val raw: String) {
    MANGA("manga"), WEBTOON("webtoon"), NOVEL("novel"), AUDIOBOOK("audiobook");

    companion object {
        fun of(raw: String?) = entries.firstOrNull { it.raw == raw } ?: WEBTOON
    }
}

data class SeriesSummary(val slug: String, val title: String, val cover: String?)

data class SeriesPage(val items: List<SeriesSummary>, val hasNext: Boolean)

/** A category a source lists its series by (Action, Romance, Manhwa…), browsed in Découvrir. */
data class Genre(val id: String, val name: String)

/** One choice of a search filter: [id] is the site's own value. */
data class FilterOption(val id: String, val label: String)

/** Number of chapters, a search filter. */
enum class ChapterRange(val label: String, val min: Int, val max: Int?) {
    UNDER_50("< 50", 0, 49), FROM_50("50 – 200", 50, 200), OVER_200("200 +", 200, null),
}

/** What a site's search can filter on (Recherche › Filtres); a source without filters has none. */
data class FilterSpec(
    val types: List<FilterOption> = emptyList(),
    val sorts: List<FilterOption> = emptyList(),
    val statuses: List<FilterOption> = emptyList(),
    /** Genre names, as the site spells them; several can be picked (series with any of them). */
    val genres: List<String> = emptyList(),
    val chapters: Boolean = false,
)

/** The filters picked: ids from a [FilterSpec]. Empty = a plain search. */
data class SearchFilters(
    val types: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
    val sort: String? = null,
    val status: String? = null,
    val chapters: ChapterRange? = null,
) {
    val count get() = types.size + genres.size + listOfNotNull(sort, status, chapters).size
    val active get() = count > 0
}

/** [id] is the source's own chapter id (Poseidon: the number as text); [locked] = premium, not readable. */
data class ChapterInfo(
    val id: String,
    val name: String,
    val number: Float,
    val date: Long,
    val locked: Boolean = false,
)

data class SeriesDetails(
    val slug: String,
    val title: String,
    val cover: String?,
    val author: String? = null,
    val artist: String? = null,
    val status: String? = null,
    val genres: List<String> = emptyList(),
    val description: String? = null,
    val kind: Kind = Kind.WEBTOON,
    /** Newest first. */
    val chapters: List<ChapterInfo> = emptyList(),
)

sealed interface ChapterContent {
    data class Images(val urls: List<String>) : ChapterContent
    /** For sources of regular books: the chapter's paragraphs. */
    data class Text(val paragraphs: List<String>) : ChapterContent
}

/** A source the user added: a [type] from the catalog, with its address and options. */
data class SourceConfig(
    val id: String,
    val type: String,
    val name: String,
    val baseUrl: String,
    val enabled: Boolean = true,
    val options: Map<String, String> = emptyMap(),
)

interface Source {
    val config: SourceConfig
    suspend fun popular(page: Int): SeriesPage
    suspend fun latest(page: Int): SeriesPage
    /** [filters]: ids from this source's [filters] (ignored by a source that has none). */
    suspend fun search(query: String, page: Int, filters: SearchFilters = SearchFilters()): SeriesPage
    suspend fun details(slug: String): SeriesDetails
    suspend fun content(slug: String, chapter: ChapterInfo): ChapterContent
    /** Headers to send with every image of this source. */
    fun imageHeaders(): Map<String, String>
    /** Where to open a series in a browser (and the WebView login). */
    fun seriesUrl(slug: String): String
    /** The genres the site lists its series by; empty when it has none. */
    suspend fun genres(): List<Genre> = emptyList()
    suspend fun genre(id: String, page: Int): SeriesPage = SeriesPage(emptyList(), false)
    /** The series most recently added to the site ("Ajouts récents"); empty when it cannot tell. */
    suspend fun added(page: Int): SeriesPage = SeriesPage(emptyList(), false)
    /** What the site's search can filter on; null when nothing. */
    suspend fun filters(): FilterSpec? = null
}

/** A boolean option of a source type, shown as a switch in the source's settings. */
data class OptionSpec(val key: String, val label: String, val hint: String, val default: Boolean)

/** An entry of the built-in catalog: what "Ajouter une source" offers. */
data class SourceType(
    val id: String,
    val name: String,
    val lang: String,
    val description: String,
    val defaultBaseUrl: String,
    val options: List<OptionSpec> = emptyList(),
    /** The site has accounts (premium chapters…): a WebView login is offered. */
    val hasLogin: Boolean = false,
    /** Null for a [WebSearch], which only opens the browser. */
    val create: ((SourceConfig, Http) -> Source)? = null,
)

object Catalog {
    val types: List<SourceType> = listOf(app.grimoire.source.poseidon.PoseidonScans.TYPE, WebSearch.TYPE)

    fun type(id: String) = types.firstOrNull { it.id == id }
}

class SourceException(message: String) : Exception(message)
