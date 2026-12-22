package app.abooks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h880dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewTest {
    @Test fun recommendationsFromOldPlaybackPositionsWithoutListeningCounters() {
        val app = RuntimeEnvironment.getApplication()
        val book = EmbeddedCatalog.author(app, "Сапковский Анджей").first()
        val oldLibrary = Library(listOf(Book(book.id, book.title)))
        fun recommendations() = runBlocking { Listening.recommendations(app, oldLibrary) }
        assertTrue(recommendations().isEmpty())
        val voice = Voice(1, "Чтец", listOf(Track(1, "1", "https://example.org/1.mp3")))
        val history = PlaybackHistory(app)
        history.save(Playing(book, voice, position = 153000, duration = 383000))
        val restored = recommendations()
        assertTrue(restored.isNotEmpty())
        assertTrue(restored.none { it.id == book.id })
        assertTrue(restored.any { candidate ->
            candidate.authors.any { it in book.authors } ||
                candidate.genre.split(" / ").any { it in book.genre.split(" / ") }
        })
        assertEquals(153000L, history.restore(book, voice).position)
    }

    @Test fun packagedCatalogAndPlaybackScreens() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val page = runBlocking { EmbeddedCatalog.search(activity, "Пушкин", null, 0) }
        assertTrue(page.total > 0)
        val sapkowski = runBlocking { Catalog.author(activity, "Сапковский Анджей") }
        val witcher = seriesGroups(sapkowski).single { it.first().cycle == "Ведьмак" }
        val series = runBlocking { Catalog.series(activity, witcher.first()) }
        val works = editions(series)
        assertEquals(1, works.first().number)
        assertEquals("Последнее желание", works.first().books.first().title)
        assertTrue(works.first().books.size > 1)
        assertTrue(works.mapNotNull { it.number }.zipWithNext().all { (first, second) -> first <= second })
        assertNull(works.last().number)
        val star = runBlocking { Catalog.author(activity, "Стар Дана") }.first { it.cycle == "Измены" }
        val starSeries = runBlocking { Catalog.series(activity, star) }
        assertTrue(starSeries.all { "Стар Дана" in it.authors })
        val levitsky = runBlocking { Catalog.author(activity, "Левицкий Андрей") }
        assertTrue(levitsky.any { it.authors.size > 1 && "Левицкий Андрей" in it.authors })
        assertTrue(levitsky.all { "Левицкий Андрей" in it.authors })
        val book = page.items.first().copy(coverUrl = null)
        val voice = Voice(1, "Чтец", listOf(Track(1, "1", "https://example.org/1.mp3")))
        Shelf.later(book)
        Shelf.saveVoice(book, voice)
        assertFalse(Shelf.state.value.saved(book.id))
        assertEquals(voice, Shelf.voice(book.id))
        Playback.publish(Playing(book, voice, position = 153000, duration = 383000))
        Playback.bookmark()
        assertEquals(Mark(0, 153000), Playback.marks.value.single())

        val mode = mutableIntStateOf(0)
        activity.setContent {
            ReaderTheme(if (mode.intValue == 1) "dark" else "light") { dark ->
                key(mode.intValue) { Reader(if (mode.intValue < 2) 1 else 0, dark) }
            }
        }
        fun render(index: Int): Int {
            mode.intValue = index
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            return bitmap.getPixel(5, view.height / 2)
        }
        val day = render(0)
        assertNotEquals(day, render(1))
        assertEquals(day, render(2))

        val selected = works.first().books.first()
        Shelf.saveVoice(selected, voice)
        Playback.publish(Playing(book, voice))
        Playback.publish(Playing(selected, voice))
        Listening.record(activity, selected, 59000)
        assertTrue(runBlocking { Listening.recommendations(activity, Shelf.state.value) }.isEmpty())
        Listening.record(activity, selected, 1000)
        val suggestions = runBlocking { Listening.recommendations(activity, Shelf.state.value) }
        assertTrue(suggestions.isNotEmpty())
        assertFalse(suggestions.any { it.title == selected.title || (it.cycleNumber ?: 1) > 1 })
        val collection = mutableIntStateOf(0)
        activity.setContent {
            ReaderTheme(if (collection.intValue == 0) "light" else "dark") { dark ->
                key(collection.intValue) {
                    Reader(if (collection.intValue == 2) 0 else 1, dark, if (collection.intValue == 0) "app.abooks.AUTHOR" else "app.abooks.SERIES")
                }
            }
        }
        fun capture(index: Int, filename: String) {
            collection.intValue = index
            repeat(18) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                Thread.sleep(60)
            }
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            assertTrue(bitmap.width > 0 && bitmap.height > 0)
            System.getProperty("screens")?.let { folder ->
                File(folder, filename).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        capture(0, "author-preview.png")
        capture(1, "series-preview.png")
        capture(2, "suggestions.png")
        controller.pause().stop().destroy()
    }
}
