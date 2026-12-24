package app.grimoire.source

import java.net.URLEncoder

/**
 * A website to search on (a bookshop, a library…): a source like the others, added, enabled or
 * disabled in Sources, but it lists nothing inside Grimoire. Its address ([SourceConfig.baseUrl])
 * holds `{q}` where the search goes (a title, an author, an ISBN…); the search opens in the
 * phone's browser, with the accounts already signed in there.
 */
object WebSearch {
    const val PLACEHOLDER = "{q}"

    val TYPE = SourceType(
        id = "web",
        name = "Recherche web",
        lang = "",
        description = "Un site où chercher un titre, un auteur ou un ISBN, ouvert dans le navigateur.",
        defaultBaseUrl = "https://",
    )

    /** On a fresh install, next to the catalog's sources. */
    val DEFAULT = SourceConfig("z-library", TYPE.id, "Z-Library", "https://fr.z-library.biz/s/{q}")

    /**
     * [DEFAULT] added to [sources] saved before it existed. The same site added by hand becomes the
     * default one, in its place and still off if it was off; its duplicates go.
     */
    fun withDefault(sources: List<SourceConfig>): List<SourceConfig> {
        val same = sources.filter { it.id == DEFAULT.id || (it.isWeb && address(it.baseUrl) == address(DEFAULT.baseUrl)) }
        val first = same.firstOrNull() ?: return sources + DEFAULT
        val kept = first.copy(id = DEFAULT.id, enabled = same.any { it.enabled })
        return sources.mapNotNull { if (it === first) kept else it.takeIf { s -> same.none { d -> d === s } } }
    }

    private fun address(url: String) = url.trim().lowercase().substringAfter("://").trimEnd('/')

    fun valid(template: String) = template.startsWith("http") && PLACEHOLDER in template

    fun url(template: String, query: String): String =
        template.replace(PLACEHOLDER, URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20"))
}

val SourceConfig.isWeb get() = type == WebSearch.TYPE.id

/** The web search's address for [query]. */
fun SourceConfig.searchUrl(query: String) = WebSearch.url(baseUrl, query)
