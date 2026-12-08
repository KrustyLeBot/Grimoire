package app.grimoire.book

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.zip.ZipFile

/**
 * One entry of the table of contents; [path] is a zip path, [fragment] an anchor inside it,
 * [level] 0 for a part or chapter, 1 for a section inside it, and so on.
 */
data class TocEntry(val title: String, val path: String, val fragment: String?, val level: Int = 0)

/**
 * An EPUB (2 or 3) opened in place: its metadata, reading order (spine) and table of contents.
 * Paths are zip entry paths, already resolved against the package document.
 */
class Epub(file: File) : Closeable {
    private val zip = ZipFile(file)

    /**
     * How much each spine item weighs in the book, close to its number of pages: its text length,
     * at least a page's worth (a cover, a title page, an image).
     */
    fun textWeights(): List<Int> = spine.map { path ->
        val text = runCatching { open(path)?.use { Chapter.decode(it.readBytes()) } }.getOrNull().orEmpty()
        textLength(text).coerceAtLeast(MIN_WEIGHT)
    }

    val title: String
    val authors: List<String>
    val language: String?
    /** The publisher's summary (`dc:description`), as plain text. */
    val description: String?
    /**
     * Every ISBN the file carries, as ISBN-13: the ones declared as such first, then any other
     * identifier holding one, then `dc:source` (often the print edition's).
     */
    val isbns: List<String>
    val isbn: String? get() = isbns.firstOrNull()
    /** The package's own identifier (a UUID…), to recognise a book without ISBN. */
    val uniqueId: String?
    val spine: List<String>
    val toc: List<TocEntry>
    val coverPath: String?

    init {
        val container = xml(read("META-INF/container.xml") ?: throw EpubException("Pas un EPUB : META-INF/container.xml manque"))
        val opfPath = container.select("rootfile").firstOrNull()?.attr("full-path")?.takeIf { it.isNotBlank() }
            ?: throw EpubException("EPUB sans document de paquetage")
        val opf = xml(read(opfPath) ?: throw EpubException("EPUB incomplet : $opfPath manque"))
        val base = opfPath.substringBeforeLast('/', "")

        val metadata = opf.children().firstOrNull()?.children()?.firstOrNull { local(it) == "metadata" }
        fun meta(name: String) = metadata?.children()?.filter { local(it) == name }.orEmpty()

        title = meta("title").firstOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: file.nameWithoutExtension
        authors = meta("creator").map { it.text().trim() }.filter { it.isNotEmpty() }
        language = meta("language").firstOrNull()?.text()?.trim()
        // Often HTML escaped inside the XML: parsed again to keep only the text.
        description = meta("description").firstOrNull()?.text()?.let { Jsoup.parse(it).text().trim() }?.ifEmpty { null }
        val identifiers = meta("identifier")
        val declared = identifiers.filter { id ->
            id.attributes().any { it.key.substringAfter(':') == "scheme" && it.value.equals("isbn", true) } || "isbn" in id.text().lowercase()
        }
        // A UUID can hold digit runs that pass an ISBN-10 check by chance.
        val others = identifiers.filterNot { it in declared || "uuid" in it.text().lowercase() }
        isbns = (declared + others + meta("source")).flatMap { Isbn.all(it.text()) }.distinct()
        val uniqueKey = opf.children().firstOrNull()?.attr("unique-identifier")
        uniqueId = (identifiers.firstOrNull { it.id() == uniqueKey } ?: identifiers.firstOrNull())?.text()?.trim()?.takeIf { it.isNotEmpty() }

        val manifest = opf.getElementsByTag("item").plus(opf.getElementsByTag("opf:item"))
            .associateBy({ it.attr("id") }, { it })
        fun path(item: Element?) = item?.attr("href")?.takeIf { it.isNotBlank() }?.let { resolve(base, it) }

        val spineEl = opf.getElementsByTag("spine").plus(opf.getElementsByTag("opf:spine")).firstOrNull()
        spine = spineEl?.children()?.filter { local(it) == "itemref" }
            ?.mapNotNull { path(manifest[it.attr("idref")]) }.orEmpty()
        if (spine.isEmpty()) throw EpubException("EPUB sans contenu lisible")

        val navItem = manifest.values.firstOrNull { "nav" in it.attr("properties").split(' ') }
        val ncxItem = manifest[spineEl?.attr("toc").orEmpty()] ?: manifest.values.firstOrNull { it.attr("media-type") == "application/x-dtbncx+xml" }
        toc = path(navItem)?.let { navToc(it) }?.takeIf { it.isNotEmpty() }
            ?: path(ncxItem)?.let { ncxToc(it) }.orEmpty()

        val coverId = meta("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
        coverPath = path(manifest.values.firstOrNull { "cover-image" in it.attr("properties").split(' ') })
            ?: path(coverId?.let { manifest[it] })
            ?: path(manifest.values.firstOrNull { it.attr("media-type").startsWith("image/") && "cover" in it.attr("id").lowercase() })
    }

    fun open(path: String): InputStream? = zip.getEntry(path)?.let { zip.getInputStream(it) }

    fun exists(path: String) = zip.getEntry(path) != null

    /** Title of the table-of-contents entry a spine item falls under (its own first entry, not a section's). */
    fun chapterTitle(spineIndex: Int): String? = sectionAt(spineIndex, null)?.let { toc[it].title }

    /**
     * The table-of-contents entry being read, as an index in [toc]: in part [spineIndex], the
     * section [fragment] (the last one reached, as the page reports it), else the part's own
     * entry; a part without entry (notes, an untitled page) falls under the chapter before it.
     */
    fun sectionAt(spineIndex: Int, fragment: String?): Int? {
        val path = spine.getOrNull(spineIndex) ?: return null
        if (fragment != null) toc.indexOfFirst { it.path == path && it.fragment == fragment }.takeIf { it >= 0 }?.let { return it }
        toc.indexOfFirst { it.path == path && it.fragment == null }.takeIf { it >= 0 }?.let { return it }
        toc.indexOfFirst { it.path == path }.takeIf { it >= 0 }?.let { first ->
            // Only sections, none reached yet: the chapter holding them when it comes just before, else the first.
            return if (first > 0 && toc[first - 1].level < toc[first].level) first - 1 else first
        }
        for (i in spineIndex - 1 downTo 0) {
            val last = toc.indexOfLast { it.path == spine[i] }
            if (last >= 0) return top(last)
        }
        return null
    }

    /** The entry and the ones it is inside, outermost first: "Chapitre", "Section". */
    fun trail(tocIndex: Int): List<TocEntry> {
        val out = mutableListOf(toc[tocIndex])
        var level = toc[tocIndex].level
        for (i in tocIndex - 1 downTo 0) {
            if (level == 0) break
            if (toc[i].level < level) {
                out.add(0, toc[i])
                level = toc[i].level
            }
        }
        return out
    }

    /** The outermost entry holding [tocIndex]. */
    private fun top(tocIndex: Int): Int {
        var i = tocIndex
        while (i > 0 && toc[i].level > 0) i--
        return i
    }

    /** The sections of part [spineIndex] the page reports reaching (ids, in table-of-contents order). */
    fun sectionIds(spineIndex: Int): List<String> =
        toc.filter { it.path == spine.getOrNull(spineIndex) }.mapNotNull { it.fragment }.distinct()

    override fun close() = zip.close()

    private fun read(path: String) = open(path)?.use { it.readBytes().toString(Charsets.UTF_8) }

    private fun navToc(path: String): List<TocEntry> {
        val doc = Jsoup.parse(read(path) ?: return emptyList())
        val nav = doc.select("nav").firstOrNull { it.attr("epub:type") == "toc" } ?: doc.select("nav").firstOrNull() ?: return emptyList()
        val dir = path.substringBeforeLast('/', "")
        // Nested lists make sections: the level is how deep the link sits.
        return nav.select("a[href]").mapNotNull { a ->
            val depth = a.parents().takeWhile { it !== nav }.count { it.tagName().equals("ol", true) || it.tagName().equals("ul", true) }
            entry(a.text(), dir, a.attr("href"), (depth - 1).coerceAtLeast(0))
        }
    }

    private fun ncxToc(path: String): List<TocEntry> {
        val doc = xml(read(path) ?: return emptyList())
        val dir = path.substringBeforeLast('/', "")
        return doc.getElementsByTag("navPoint").mapNotNull { p ->
            val label = p.children().firstOrNull { local(it) == "navLabel" }?.text().orEmpty()
            val src = p.children().firstOrNull { local(it) == "content" }?.attr("src").orEmpty()
            entry(label, dir, src, p.parents().count { local(it) == "navPoint" })
        }
    }

    private fun entry(title: String, dir: String, href: String, level: Int): TocEntry? {
        if (href.isBlank() || title.isBlank()) return null
        return TocEntry(title.trim(), resolve(dir, href.substringBefore('#')), href.substringAfter('#', "").ifEmpty { null }, level)
    }

    companion object {
        /** About a page of text on a phone: what an image or a title page counts for. */
        const val MIN_WEIGHT = 600

        private val TAGS = Regex("<[^>]*>")
        private val HEAD = Regex("<head\\b[\\s\\S]*?</head\\s*>", RegexOption.IGNORE_CASE)
        private val SPACES = Regex("\\s+")

        /** Characters of text in a chapter's markup (head, tags and extra spaces left out). */
        fun textLength(markup: String): Int =
            TAGS.replace(HEAD.replace(markup, " "), " ").replace(SPACES, " ").trim().length

        private fun xml(text: String): Document = Jsoup.parse(text, "", Parser.xmlParser())

        private fun local(e: Element) = e.tagName().substringAfter(':')

        /** [href] relative to the folder [dir] of the document that holds it, as a zip path. */
        fun resolve(dir: String, href: String): String {
            val clean = href.substringBefore('#').replace(" ", "%20")
            val folder = if (dir.isEmpty()) "" else dir.replace(" ", "%20") + "/"
            val path = runCatching { URI("file:///$folder").resolve(clean).path }.getOrNull()
                ?: return (if (dir.isEmpty()) "" else "$dir/") + href.substringBefore('#')
            return path.removePrefix("/")
        }
    }
}

class EpubException(message: String) : Exception(message)
