package app.grimoire.data

import app.grimoire.source.Kind
import app.grimoire.source.SourceConfig
import app.grimoire.source.WebSearch
import app.grimoire.source.isWeb
import org.json.JSONArray
import org.json.JSONObject

/** The synced files' JSON (docs/SPECS.md §3), apart from the file handling so it can be tested. */
object Codec {
    const val FORMAT_VERSION = 1

    /**
     * `defaults` in sources.json: the default sources the file already had. Without it, the file is
     * older than [WebSearch.DEFAULT], which is added; with it, one removed by hand stays removed.
     */
    private const val DEFAULTS = 1

    /** sources.json holds the sources, web searches included (type "web"). */
    fun sources(list: List<SourceConfig>): String = root().put("defaults", DEFAULTS).put(
        "sources",
        JSONArray(list.map { s ->
            JSONObject().put("id", s.id).put("type", s.type).put("name", s.name).put("baseUrl", s.baseUrl)
                .put("enabled", s.enabled).put("options", JSONObject(s.options as Map<*, *>))
        }),
    ).toString(2)

    /**
     * The sources. Older versions kept the web searches apart (`web_searches`: name and url): they
     * come back as enabled sources of type "web", and are written with the others from then on.
     */
    fun sources(text: String): List<SourceConfig> {
        val root = check(text)
        val list = objects(root.optJSONArray("sources")).map { o ->
            val options = o.optJSONObject("options")
            SourceConfig(
                id = o.getString("id"), type = o.getString("type"), name = o.optString("name"), baseUrl = o.getString("baseUrl"),
                enabled = o.optBoolean("enabled", true),
                options = options?.keys()?.asSequence()?.associateWith { options.getString(it) }.orEmpty(),
            )
        }
        val taken = list.map { it.id }.toMutableSet()
        val legacy = objects(root.optJSONArray("web_searches"))
            .filter { o -> list.none { it.isWeb && it.baseUrl == o.getString("url") } }
            .map { o ->
                val id = newId(WebSearch.TYPE.id, taken).also { taken += it }
                SourceConfig(id, WebSearch.TYPE.id, o.optString("name").ifBlank { WebSearch.TYPE.name }, o.getString("url"))
            }
        val all = list + legacy
        return if (root.optInt("defaults") < DEFAULTS) WebSearch.withDefault(all) else all
    }

    /** "type", then "type-2", "type-3"… : the first id not [taken]. */
    fun newId(type: String, taken: Set<String>): String =
        generateSequence(1) { it + 1 }.map { if (it == 1) type else "$type-$it" }.first { it !in taken }

    fun library(list: List<LibraryItem>): String = root().put(
        "items",
        JSONArray(list.map { i ->
            JSONObject().put("source", i.source).put("slug", i.slug).put("title", i.title).put("cover", i.cover)
                .put("kind", i.kind.raw).put("added", i.added)
                .apply { if (i.isbns.isNotEmpty()) put("isbns", JSONArray(i.isbns)) }
                .apply { if (i.link != null) put("link", i.link) }
                .apply { if (i.page != null) put("page", i.page) }
                .apply { if (i.file != null) put("file", i.file) }
                .apply { if (i.isbn != null) put("isbn", i.isbn) }
                .apply { if (i.audio != null) put("audio", audio(i.audio)) }
        }),
    ).toString(2)

    fun library(text: String): List<LibraryItem> = objects(check(text).optJSONArray("items")).map { o ->
        LibraryItem(
            source = o.getString("source"), slug = o.getString("slug"), title = o.optString("title"),
            cover = o.optString("cover").ifBlank { null }, kind = Kind.of(o.optString("kind")), added = o.optLong("added"),
            isbns = o.optJSONArray("isbns")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
            link = o.optString("link").ifBlank { null },
            page = o.optString("page").ifBlank { null },
            file = o.optString("file").ifBlank { null },
            isbn = o.optString("isbn").ifBlank { null },
            audio = o.optJSONObject("audio")?.let(::audio),
        )
    }

    private fun audio(a: AudioInfo): JSONObject = JSONObject()
        .apply { if (a.asin != null) put("asin", a.asin) }
        .put("authors", JSONArray(a.authors)).put("narrators", JSONArray(a.narrators))
        .put("duration", a.duration)
        .put("chapters", JSONArray(a.chapters.map { JSONObject().put("title", it.title).put("start", it.start) }))
        .apply { if (a.description != null) put("description", a.description) }
        .apply { if (a.series != null) put("series", a.series) }

    private fun audio(o: JSONObject) = AudioInfo(
        asin = o.optString("asin").ifBlank { null },
        authors = strings(o.optJSONArray("authors")),
        narrators = strings(o.optJSONArray("narrators")),
        duration = o.optLong("duration"),
        chapters = objects(o.optJSONArray("chapters")).map { AudioChapter(it.optString("title"), it.optLong("start")) },
        description = o.optString("description").takeIf { !o.isNull("description") && it.isNotBlank() && it != "null" },
        series = o.optString("series").takeIf { !o.isNull("series") && it.isNotBlank() && it != "null" },
    )

    private fun strings(arr: JSONArray?): List<String> = List(arr?.length() ?: 0) { arr!!.getString(it) }

    fun progress(map: Map<String, SeriesProgress>): String {
        val series = JSONObject()
        map.forEach { (key, p) ->
            series.put(
                key,
                JSONObject()
                    .put("read", JSONObject(p.read as Map<*, *>))
                    .put("pages", JSONObject(p.pages as Map<*, *>))
                    .put("mode", p.mode)
                    .put("last", p.last?.let {
                        JSONObject().put("chapter", it.chapter).put("name", it.chapterName).put("page", it.page)
                            .put("pages", it.pages).put("at", it.at)
                            .apply { if (it.overall != null) put("overall", it.overall) }
                    }),
            )
        }
        return root().put("series", series).toString(2)
    }

    fun progress(text: String): Map<String, SeriesProgress> {
        val series = check(text).optJSONObject("series") ?: return emptyMap()
        return series.keys().asSequence().associateWith { key ->
            val o = series.getJSONObject(key)
            val read = o.optJSONObject("read")
            val pages = o.optJSONObject("pages")
            SeriesProgress(
                read = read?.keys()?.asSequence()?.associateWith { read.getLong(it) }.orEmpty(),
                pages = pages?.keys()?.asSequence()?.associateWith { pages.getInt(it) }.orEmpty(),
                mode = o.optString("mode").ifBlank { null },
                last = o.optJSONObject("last")?.let {
                    LastRead(
                        it.getString("chapter"), it.optString("name"), it.optInt("page"), it.optInt("pages"), it.optLong("at"),
                        if (it.has("overall")) it.optInt("overall") else null,
                    )
                },
            )
        }
    }

    private fun root() = JSONObject().put("format_version", FORMAT_VERSION)

    private fun check(text: String): JSONObject {
        val o = JSONObject(text)
        val version = o.optInt("format_version", 1)
        require(version <= FORMAT_VERSION) { "format $version trop récent pour cette version de Grimoire" }
        return o
    }

    private fun objects(arr: JSONArray?): List<JSONObject> = List(arr?.length() ?: 0) { arr!!.getJSONObject(it) }
}
