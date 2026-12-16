package app.grimoire.data

import app.grimoire.source.Kind
import app.grimoire.source.SourceConfig
import app.grimoire.source.searchUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CodecTest {
    @Test
    fun sourcesRoundTrip() {
        val list = listOf(SourceConfig("poseidon-scans", "poseidon-scans", "Poseidon", "https://poseidon-scans.net", true, mapOf("show_premium" to "true")))
        assertEquals(list, Codec.sources(Codec.sources(list)))
        val web = SourceConfig("web", "web", "Ma librairie", "https://example.org/s/{q}", false)
        assertEquals(list + web, Codec.sources(Codec.sources(list + web)))
        assertEquals("https://example.org/s/Le%20Petit%20Prince", web.searchUrl(" Le Petit Prince "))
    }

    @Test
    fun audiobookRoundTripAndPosition() {
        val item = LibraryItem(
            "audio", "asin-B07SC4FK1Y", "Le Messie de Dune", "https://c", Kind.AUDIOBOOK, 5,
            audio = AudioInfo("B07SC4FK1Y", listOf("Frank Herbert"), listOf("Benjamin Jungers"), 37_200_000, listOf(AudioChapter("Un", 0), AudioChapter("Deux", 60_000)), "Résumé", "Dune, tome 2"),
        )
        assertEquals(listOf(item), Codec.library(Codec.library(listOf(item))))
        var d = Ops.addAudiobook(item.copy(title = "x", cover = null, audio = AudioInfo(duration = 0)))(AppData())
        d = Ops.addAudiobook(item)(d)
        assertEquals(item.copy(title = "Le Messie de Dune"), d.library.single())
        d = Ops.audioPosition(item.key, 1, "Deux", 30, 120, now = 7)(d)
        assertEquals(LastRead("1", "Deux", 30, 120, 7, 250), d.progress[item.key]!!.last)
    }

    /** Web searches of older versions, kept apart, come back as enabled "web" sources. */
    @Test
    fun legacyWebSearches() {
        val text = """{"format_version":1,"sources":[{"id":"web","type":"web","name":"A","baseUrl":"https://a.org/{q}","enabled":false}],
            "web_searches":[{"name":"A","url":"https://a.org/{q}"},{"name":"B","url":"https://b.org/?s={q}"}]}"""
        assertEquals(
            listOf(
                SourceConfig("web", "web", "A", "https://a.org/{q}", false),
                SourceConfig("web-2", "web", "B", "https://b.org/?s={q}"),
            ),
            Codec.sources(text),
        )
        val data = AppData(sources = Codec.sources(text))
        assertEquals(listOf("web-2"), data.webSearches.map { it.id })
        assertEquals(emptyList<SourceConfig>(), data.readable)
    }

    @Test
    fun libraryRoundTrip() {
        val list = listOf(
            LibraryItem("p", "solo", "Solo", "https://x/c.webp", Kind.MANGA, 1000),
            LibraryItem("p", "tower", "Tower", null, Kind.WEBTOON, 2000),
            LibraryItem("files", "isbn-9782070612758", "Le Petit Prince", null, Kind.NOVEL, 3000, listOf("9782070612758", "9780306406157"), "https://example.org/dl/1.epub", "https://example.org/livre/1", "Le Petit Prince - Antoine de Saint-Exupéry.epub", "9782070612758"),
        )
        assertEquals(list, Codec.library(Codec.library(list)))
    }

    @Test
    fun progressRoundTrip() {
        val map = mapOf(
            "p:solo" to SeriesProgress(mapOf("1" to 10L, "2.5" to 20L), LastRead("3", "Chapitre 3", 4, 12, 30), "pages", mapOf("3" to 4)),
            "files:isbn-1" to SeriesProgress(mapOf("book" to 40L), LastRead("2", "Partie 3", 500, 9, 40, 734)),
            "p:tower" to SeriesProgress(),
        )
        assertEquals(map, Codec.progress(Codec.progress(map)))
    }

    @Test
    fun refusesNewerFormat() {
        assertThrows(Exception::class.java) { Codec.library("""{"format_version":99,"items":[]}""") }
    }
}
