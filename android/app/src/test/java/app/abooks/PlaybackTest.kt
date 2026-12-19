package app.abooks

import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy

class PlaybackTest {
    @get:Rule val folder = TemporaryFolder()
    private val book = Book(123, "Повести Белкина")
    private val voice = Voice(3, "Чтец", listOf(
        Track(10, "Выстрел", "https://example.org/1.mp3"),
        Track(20, "Метель", "https://example.org/2.mp3"),
    ), expiresAt = 1L)

    @Test fun widgetCanRestoreOfflineAfterProcessDeathEvenWhenAnotherVoiceWasDownloaded() {
        val prefs = preferences()
        val before = PlaybackHistory(prefs)
        before.speed = 1.25f
        val now = Playing(book, voice, chapter = 1, position = 5000, duration = 10000, playing = true, sleepMinutes = 15)
        before.save(now)
        before.saveMarks(now, listOf(Mark(0, 4000), Mark(1, 2000)))

        val serialized = voice.toJson().toString()
        val restored = PlaybackHistory(prefs)
        val paused = restored.last(
            { id -> book.takeIf { it.id == id } },
            { listOf(voice.copy(voiceId = 4), parseVoice(JSONObject(serialized))) },
        )
        assertFalse(paused.playing)
        assertEquals(0, paused.sleepMinutes)
        assertEquals(1.25f, paused.speed, 0f)
        assertEquals(0.75f, restored.progress(book.id), 0f)
        assertEquals(listOf(Mark(0, 4000), Mark(1, 2000)), restored.marks(paused))
        assertTrue(restored.marks(paused.copy(voice = voice.copy(voiceId = 4))).isEmpty())

        val resumed = paused.starting()
        assertTrue(resumed.playing)
        assertEquals(5000L, resumed.position)
        assertEquals(3, resumed.voice?.voiceId)
        val playlist = requireNotNull(resumed.voice)
        val links = ChapterLinks(book, playlist) { error("Offline resume must not fetch a manifest") }
        val file = folder.newFile("Глава 20.mp3").apply { writeText("downloaded") }
        val uri = links.resolve(playlist.tracks[resumed.chapter].index, file)
        assertEquals(file.toURI().toASCIIString(), uri)
    }

    @Test fun noAutoplayWhenBookRemovedOrVoiceMissing() {
        val history = PlaybackHistory(preferences())
        history.save(Playing(book, voice))
        assertNull(history.last({ null }, { error("Missing book") }).book)
        assertNull(history.last({ book }, { listOf(voice.copy(voiceId = 99)) }).voice)
        history.forget()
        assertNull(history.last({ error("No last book") }, { error("No playlist") }).book)
    }

    @Test fun finishedBookRestartsFromFirstChapterOnExplicitPlay() {
        val finished = Playing(book, voice, chapter = 1, position = 5000, duration = 5000)
        assertEquals(1f, finished.fraction, 0f)
        assertEquals(0, finished.starting().chapter)
        assertEquals(0L, finished.starting().position)
        assertEquals(5000L, finished.copy(chapter = 0).starting().position)
    }

    @Test fun expiredAndRejectedUrlsRefreshByVoiceAndTrackNumber() {
        val missing = File(folder.root, "missing")
        var requests = 0
        val links = ChapterLinks(book, voice) {
            requests++
            val updated = voice.tracks.reversed().map { it.copy(url = "https://example.org/$requests/${it.index}") }
            Manifest(book, listOf(voice.copy(voiceId = 1), voice.copy(tracks = updated, expiresAt = null)))
        }
        assertEquals("https://example.org/1/20", links.resolve(20, missing))
        val first = links.resolve(10, missing)
        assertEquals("https://example.org/1/10", first)
        assertEquals("https://example.org/2/10", links.resolve(10, missing, rejected = first))
        assertEquals(2, requests)
    }

    @Test fun missingVoiceNeverFallsBackToDifferentNarrator() {
        val links = ChapterLinks(book, voice) { Manifest(book, listOf(voice.copy(voiceId = 1))) }
        assertThrows(IOException::class.java) { links.resolve(10, File(folder.root, "missing")) }
    }

    // Exercise the same keys and defaults across two history instances without an emulator.
    private fun preferences(): SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(
            SharedPreferences::class.java, SharedPreferences.Editor::class.java
        )) { proxy, method, args ->
            when (method.name) {
                "edit" -> proxy
                "putInt", "putFloat", "putLong", "putString" -> proxy.also {
                    values[args!![0] as String] = args[1]
                }
                "getInt", "getFloat", "getLong", "getString" -> values[args!![0] as String] ?: args[1]
                "remove" -> proxy.also { values.remove(args!![0] as String) }
                "apply" -> null
                else -> error(method.name)
            }
        } as SharedPreferences
    }
}
