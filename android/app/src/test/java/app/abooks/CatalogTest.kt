package app.abooks

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CatalogTest {
    private val book = Book(185843, "Клуб искателей мертвецов")
    private val fixture by lazy { File("../../tests/fixtures/book-185843.html").readText() }

    @Test fun pageMatchesBackendFixture() {
        val result = BookPage.parse(book, fixture)
        assertTrue(result.book.description.startsWith("Атмосферный детективный квест"))
        val voice = result.voices.single()
        assertEquals(1, voice.voiceId)
        assertEquals("Федоров Кирилл", voice.narrator)
        assertEquals(1797761777L, voice.expiresAt)
        assertEquals(32, voice.tracks.size)
        voice.tracks.forEachIndexed { index, track ->
            assertEquals(index + 1, track.index)
            assertEquals(track.index.toString(), track.title)
            assertTrue(track.url.endsWith("/185843/1/${track.index}.mp3"))
        }
    }

    @Test fun separateReadersAndMalformedPlaylists() {
        val raw = fixture.substringAfter("strDecode(\"").substringBefore("\")")
        fun section(id: Int, name: String, data: String) = """
            <section id="content-tab$id">
                <button data-voice="$id"></button>
                Озвучивает: <a>$name</a><br>
                <script>var file = strDecode("$data");</script>
            </section>"""
        val html = section(1, "Ошибка", "bad data") +
            section(2, "Первый", raw) + section(3, "Второй", raw)
        val voices = BookPage.parse(book, html).voices
        assertEquals(listOf(2, 3), voices.map { it.voiceId })
        assertEquals(listOf("Первый", "Второй"), voices.map { it.narrator })
    }

    @Test fun serverManifestHandlesNullsAndUnsignedAudio() {
        val json = JSONObject("""
            {"book":{"id":17,"title":"Книга","narrator":"Чтец","coverUrl":null,"durationSec":null},
             "voices":[{"voiceId":5,"narrator":null,"expiresAt":null,"tracks":[
                {"index":1,"title":"","url":"https://archive.org/example.mp3"}
             ]}]}
        """)
        val result = Catalog.parseManifest(json)
        assertNull(result.book.coverUrl)
        assertEquals(0, result.book.durationSec)
        val voice = result.voices.single()
        assertNull(voice.expiresAt)
        assertEquals("Чтец", voice.narrator)
        assertEquals(Track(1, "1", "https://archive.org/example.mp3"), voice.tracks.single())
    }

    @Test fun searchNormalizesSpellingAndAcronyms() {
        assertEquals(listOf("стикс"), EmbeddedCatalog.tokens(" С-Т-И-К-С. "))
        assertEquals(listOf("stiks"), EmbeddedCatalog.tokens("S T I K S"))
        assertEquals(listOf("артем", "каменистый"), EmbeddedCatalog.tokens("Артём, Каменистый"))
        assertEquals(emptyList<String>(), EmbeddedCatalog.tokens("!?"))
    }

    @Test fun oldSavedBooksKeepCycleNumberAndAuthors() {
        val old = parseBook(JSONObject("""{"id":17,"title":"Книга","author":"Первый, Второй","cycle":"Цикл · 12"}"""))
        assertEquals("Цикл", old.cycle)
        assertEquals(12, old.cycleNumber)
        assertEquals(listOf("Первый", "Второй"), old.authors)
        assertEquals(old, parseBook(old.toJson()))
        val unnumbered = old.copy(cycle = "Цикл · 12", cycleNumber = null)
        assertEquals(unnumbered, parseBook(unnumbered.toJson()))
    }
}
