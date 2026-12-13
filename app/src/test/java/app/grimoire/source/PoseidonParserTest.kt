package app.grimoire.source

import app.grimoire.source.poseidon.PoseidonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseidonParserTest {
    private val future = "2999-01-01T00:00:00.000Z"
    private val past = "2001-01-01T00:00:00.000Z"

    private fun rsc(premiumUser: Boolean) = """
        0:["$","div",null,{"children":"${'$'}L1"}]
        1:{"isPremiumUser":$premiumUser,"manga":{"slug":"solo","chapters":[
        {"number":1,"title":"","createdAt":"2024-01-01T00:00:00.000Z","isPremium":false},
        {"number":2.5,"title":"Le retour","createdAt":"2024-02-01T00:00:00.000Z","isPremium":true,"premiumUntil":"$past"},
        {"number":3,"title":"","createdAt":"2024-03-01T00:00:00.000Z","isPremium":true,"premiumUntil":"$future"}]}}
    """.trimIndent().replace("\n{", "{").replace("[\n", "[")

    @Test
    fun hidesPremiumByDefault() {
        val chapters = PoseidonParser.chapters(rsc(false), showPremium = false)!!
        assertEquals(listOf("2.5", "1"), chapters.map { it.id })
        assertEquals("Chapitre 2.5 - Le retour", chapters[0].name)
        assertEquals("Chapitre 1", chapters[1].name)
    }

    @Test
    fun showsLockedPremium() {
        val chapters = PoseidonParser.chapters(rsc(false), showPremium = true)!!
        assertEquals("3", chapters[0].id)
        assertTrue(chapters[0].locked)
        assertTrue(chapters[0].name.startsWith("🔒"))
    }

    @Test
    fun premiumUserReadsEverything() {
        val chapters = PoseidonParser.chapters(rsc(true), showPremium = false)!!
        assertEquals(3, chapters.size)
        assertFalse(chapters.any { it.locked })
    }

    @Test
    fun partialStreamIsNull() {
        assertNull(PoseidonParser.chapters("""0:["$","div",null,{}]""", showPremium = false))
    }

    @Test
    fun popular() {
        val list = PoseidonParser.popular("""0:{"top":[{"id":1,"title":"Solo","slug":"solo"},{"id":2,"title":"Tower","slug":"tower"}]}""")!!
        assertEquals(listOf("solo", "tower"), list.map { it.slug })
    }

    @Test
    fun search() {
        val html = """
            <div class="grid">
              <a class="block group" href="/serie/solo-leveling"><img alt="x" srcset="/_next/image?url=%2Fstorage%2Fcovers%2Fsolo.webp&amp;w=256 1x"><h2>Solo Leveling</h2></a>
              <a class="block group" href="/serie/tower?x=1"><h2>Tower</h2></a>
            </div>
            <nav aria-label="Pagination"><a href="?page=2">Suivant</a></nav>
        """
        val page = PoseidonParser.search(html, "https://poseidon-scans.net")
        assertEquals(listOf("solo-leveling", "tower"), page.items.map { it.slug })
        assertEquals("https://poseidon-scans.net/api/covers/solo.webp", page.items[0].cover)
        assertNull(page.items[1].cover)
        assertTrue(page.hasNext)
    }

    @Test
    fun details() {
        val flight = """0:{"title":"Solo","slug":"solo","description":" Un chasseur. ","status":"en cours","author":"Chugong","categories":[{"name":"action"},{"name":"manga"}]}"""
        val push = "[1," + kotlinx.serialization.json.JsonPrimitive(flight + "\n") + "]"
        val html = "<html><body><script>self.__next_f.push($push)</script></body></html>"
        val d = PoseidonParser.details(html)!!
        assertEquals("Solo", d.title)
        assertEquals("En cours", d.status)
        assertEquals("Un chasseur.", d.description)
        assertEquals(listOf("Action", "Manga"), d.genres)
        assertEquals(Kind.MANGA, d.kind)
    }

    @Test
    fun genres() {
        val html = """<ul><li><a class="group" href="/genres/action"><div><h3 class="x">Action</h3><span>654 séries</span></div></a></li>
            <li><a href="/genres/arts-martiaux"><h3>Arts Martiaux</h3></a></li><li><a href="/genres">Genres</a></li></ul>"""
        assertEquals(listOf(Genre("action", "Action"), Genre("arts-martiaux", "Arts Martiaux")), PoseidonParser.genres(html))
    }

    @Test
    fun genrePage() {
        val html = """<ul aria-label="Séries Action"><li><a title="Lire" href="/serie/catastrophic-necromancer"><img src="x"/>
            <h2>Catastrophic Necromancer</h2></a></li><li><a href="/serie/pick-me-up-2334"><h2>Pick Me Up</h2></a></li></ul>
            <nav><a href="/genres/action?page=2">2</a><a href="/genres/action?page=28">28</a></nav>"""
        val page = PoseidonParser.genre(html, "action", 1) { "https://p/api/covers/$it.webp" }
        assertEquals(listOf("catastrophic-necromancer", "pick-me-up-2334"), page.items.map { it.slug })
        assertEquals("Pick Me Up", page.items[1].title)
        assertEquals("https://p/api/covers/pick-me-up-2334.webp", page.items[1].cover)
        assertTrue(page.hasNext)
        assertFalse(PoseidonParser.genre(html, "action", 28) { it }.hasNext)
    }

    @Test
    fun filterTags() {
        val html = """<script>self.__next_f.push([1,"5:[\"${'$'}\",\"${'$'}L9\",null,{\"allTags\":[\"Académie\",\"Action\",\"Arts Martiaux\"],\"allTypes\":[\"MANGA\",\"MANHWA\"]}]"])</script>"""
        val (genres, types) = PoseidonParser.filterTags(html)
        assertEquals(listOf("Académie", "Action", "Arts Martiaux"), genres)
        assertEquals(listOf("MANGA", "MANHWA"), types)
        assertEquals("Manhwa", PoseidonParser.typeLabel("MANHWA"))
    }

    @Test
    fun searchUrl() {
        val base = "https://poseidon-scans.net"
        assertEquals("$base/series?search=solo+leveling&page=2", PoseidonParser.searchUrl(base, " solo leveling ", 2))
        val filters = SearchFilters(types = setOf("MANGA"), genres = setOf("Romance", "Action"), sort = "popular", status = "en cours", chapters = ChapterRange.FROM_50)
        assertEquals(
            "$base/series?tags=MANGA%2CAction%2CRomance&sortBy=popular&status=en+cours&minChapters=50&maxChapters=200",
            PoseidonParser.searchUrl(base, "", 1, filters),
        )
        assertEquals("$base/series", PoseidonParser.searchUrl(base, "", 1))
    }
}
