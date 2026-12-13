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

    fun valid(template: String) = template.startsWith("http") && PLACEHOLDER in template

    fun url(template: String, query: String): String =
        template.replace(PLACEHOLDER, URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20"))
}

val SourceConfig.isWeb get() = type == WebSearch.TYPE.id

/** The web search's address for [query]. */
fun SourceConfig.searchUrl(query: String) = WebSearch.url(baseUrl, query)
