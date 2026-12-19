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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h880dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewTest {
    @Test fun packagedCatalogAndPlaybackScreens() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val page = runBlocking { EmbeddedCatalog.search(activity, "Пушкин", null, 0) }
        assertTrue(page.total > 0)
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
        controller.pause().stop().destroy()
    }
}
