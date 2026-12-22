package app.abooks

import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import androidx.media3.session.MediaButtonReceiver
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeadsetTest {
    @Test fun completedVoiceCleanupPreservesAnotherRecordingAndBookmarks() {
        val app = RuntimeEnvironment.getApplication()
        val book = Book(987, "Тест загрузки")
        val voice = Voice(3, "Чтец", listOf(Track(1, "1", "https://example.org/1.mp3")))
        val file = Downloads.file(app, book.id, voice.voiceId, 1)
        file.parentFile!!.mkdirs()
        file.writeText("audio")
        Downloads.start(book, voice)
        Playback.publish(Playing(book, voice, position = 21000))
        Playback.bookmark()
        fun waitFor(condition: () -> Boolean) {
            repeat(150) {
                if (condition()) return
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                Thread.sleep(20)
            }
            assertTrue(condition())
        }
        waitFor { Downloads.state.value[book.id]?.complete == true }
        Downloads.remove(book.id, 4)
        Downloads.remove(book.id, voice.voiceId)
        waitFor { !file.exists() && Downloads.state.value[book.id] == null }
        assertEquals(book, Shelf.book(book.id))
        assertEquals(21000L, Playback.marks.value.single().position)
    }

    @Test fun mediaPlayRestoresTheSavedQueueWithoutActivity() {
        val app = RuntimeEnvironment.getApplication()
        val book = Book(12345, "Проверка")
        val voice = Voice(3, "Чтец", listOf(Track(1, "1", "https://example.org/1.mp3"),
            Track(2, "2", "https://example.org/2.mp3")))
        Shelf.saveVoice(book, voice)
        Playback.speed(1.25f)
        Playback.publish(Playing(book, voice, chapter = 1, position = 12345, duration = 20000))
        Playback.init(app)
        val button = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT,
            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        MediaButtonReceiver().onReceive(app, button)
        val launch = shadowOf(app).nextStartedService
        assertEquals(PlaybackService::class.java.name, launch.component?.className)
        val controller = Robolectric.buildService(PlaybackService::class.java, launch).create()
        try {
            controller.startCommand(0, 1)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            val player = controller.get().sessions.single().player
            assertEquals(2, player.mediaItemCount)
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(12345L, player.currentPosition)
            assertEquals(1.25f, player.playbackParameters.speed, 0.001f)
            assertTrue(player.playWhenReady)
        } finally {
            controller.destroy()
        }
    }
}
