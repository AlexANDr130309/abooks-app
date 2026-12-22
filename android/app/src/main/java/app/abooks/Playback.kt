package app.abooks

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray

data class Playing(
    val book: Book? = null,
    val voice: Voice? = null,
    val chapter: Int = 0, // Index into voice.tracks, independent of the CDN track number.
    val position: Long = 0,
    val duration: Long = 0,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val speed: Float = 1f,
    val sleepMinutes: Int = 0,
    val error: String? = null,
) {
    internal val key get() = "${book?.id}:${voice?.voiceId}"
    internal fun starting(): Playing {
        val replay = chapter == voice?.tracks?.lastIndex && duration > 0 && position >= duration
        val target = if (replay) copy(chapter = 0, position = 0, duration = 0) else this
        return target.copy(playing = true, loading = true, error = null)
    }

    internal val fraction: Float get() {
        val count = voice?.tracks?.size ?: return 0f
        if (count == 0) return 0f
        val part = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        return (chapter + part) / count
    }
}

data class Mark(val chapter: Int, val position: Long)

/** Restore only the last *played* voice. Downloads can change Shelf's first voice independently. */
internal class PlaybackHistory(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("playback", Context.MODE_PRIVATE))

    // Older versions saved positions before the listening-time counter existed.
    // Use these as a hint only. Seeking is not a measurement of listening time.
    fun previousProgress(): Map<Int, Float> {
        val saved = prefs.all
        return buildMap {
            for ((key, value) in saved) {
                if (!key.startsWith("progress:") || value !is Float) continue
                val id = key.substringAfter(':').toIntOrNull() ?: continue
                val track = "$id:${saved["voice:$id"]}"
                val chapter = saved["chapter:$track"] as? Int ?: 0
                val position = saved["position:$track"] as? Long ?: 0L
                if (chapter > 0 || position >= 60_000 || value >= 1f) put(id, value.coerceIn(0f, 1f))
            }
        }
    }

    var speed: Float
        get() = prefs.getFloat("speed", 1f)
        set(value) { prefs.edit().putFloat("speed", value).apply() }

    fun last(bookById: (Int) -> Book?, voicesById: (Int) -> List<Voice>): Playing {
        val id = prefs.getInt("last", -1)
        val empty = Playing(speed = speed)
        if (id < 0) return empty
        val book = bookById(id) ?: return empty
        val voiceId = prefs.getInt("voice:$id", -1)
        val voice = voicesById(id).firstOrNull { it.voiceId == voiceId && it.tracks.isNotEmpty() } ?: return empty
        return restore(book, voice)
    }

    fun restore(book: Book, voice: Voice): Playing {
        val key = "${book.id}:${voice.voiceId}"
        val saved = prefs.getInt("chapter:$key", 0)
        val chapter = saved.coerceIn(voice.tracks.indices)
        return Playing(
            book = book, voice = voice, speed = speed, chapter = chapter,
            position = if (chapter == saved) prefs.getLong("position:$key", 0L) else 0L,
            duration = if (chapter == saved) prefs.getLong("duration:$key", 0L) else 0L,
        )
    }

    fun marks(now: Playing): List<Mark> {
        val voice = now.voice ?: return emptyList()
        val stored = runCatching { JSONArray(prefs.getString("marks:${now.key}", "[]")) }.getOrNull()
        return buildList {
            if (stored != null) for (i in 0 until stored.length()) {
                val pair = stored.optJSONArray(i) ?: continue
                val chapter = pair.optInt(0, -1)
                if (chapter in voice.tracks.indices) add(Mark(chapter, pair.optLong(1).coerceAtLeast(0)))
            }
        }
    }

    fun saveMarks(now: Playing, list: List<Mark>) {
        val stored = JSONArray()
        for (mark in list) stored.put(JSONArray().put(mark.chapter).put(mark.position))
        prefs.edit().putString("marks:${now.key}", stored.toString()).apply()
    }

    fun save(next: Playing) {
        if (next.book != null && next.voice != null) {
            val id = next.book.id
            prefs.edit()
                .putInt("last", id)
                .putInt("voice:$id", next.voice.voiceId)
                .putInt("chapter:${next.key}", next.chapter)
                .putLong("position:${next.key}", next.position)
                .putLong("duration:${next.key}", next.duration)
                .putFloat("progress:$id", next.fraction)
                .apply()
        }
    }

    fun progress(bookId: Int) = prefs.getFloat("progress:$bookId", 0f)
    fun forget() { prefs.edit().remove("last").apply() }
}

/** UI and widgets share the service's main looper. No player is allocated until the first play. */
@MainThread
object Playback {
    private lateinit var app: Context
    private lateinit var history: PlaybackHistory
    private val current = MutableStateFlow(Playing())
    private val bookmarks = MutableStateFlow<List<Mark>>(emptyList())
    val state: StateFlow<Playing> = current
    val marks: StateFlow<List<Mark>> = bookmarks
    internal var service: PlaybackService? = null

    fun init(context: Context) {
        app = context.applicationContext
        history = PlaybackHistory(app)
        current.value = history.last(Shelf::book, Shelf::voices)
        bookmarks.value = history.marks(current.value)
    }

    internal fun publish(next: Playing, persist: Boolean = true) {
        val old = current.value
        current.value = next
        if (persist) history.save(next)
        if (old.playing != next.playing || old.key != next.key || old.chapter != next.chapter) {
            Widgets.update(app)
        }
    }

    fun progress(bookId: Int): Float = if (current.value.book?.id == bookId) {
        current.value.fraction
    } else history.progress(bookId)

    fun play(book: Book, voice: Voice) {
        if (voice.tracks.isEmpty()) {
            current.value = current.value.copy(error = "В этой озвучке нет глав")
            return
        }
        service?.snapshot()
        Shelf.saveVoice(book, voice)
        val selected = history.restore(book, voice).copy(sleepMinutes = current.value.sleepMinutes)
        bookmarks.value = history.marks(selected)
        start(selected)
    }

    private fun start(selected: Playing) {
        if (selected.voice == null || selected.book == null) return
        val target = selected.starting()
        publish(target)
        val active = service
        if (active != null) {
            active.resumePlayback()
        } else {
            // This also works from the widget receiver while no Activity is alive.
            try {
                app.startForegroundService(Intent(app, PlaybackService::class.java).setAction(PlaybackService.START))
            } catch (_: IllegalStateException) {
                publish(target.copy(playing = false, loading = false, error = "Откройте плеер, чтобы продолжить"))
            }
        }
    }

    fun toggle() {
        val now = current.value
        if (!now.playing) start(now) else pause()
    }

    private fun pause() {
        service?.pausePlayback() ?: publish(current.value.copy(playing = false, loading = false))
    }

    fun skip(seconds: Int) {
        val now = current.value
        val target = now.position + seconds * 1000L
        if (now.duration > 0 && target >= now.duration && now.chapter < (now.voice?.tracks?.lastIndex ?: 0)) {
            move(now.chapter + 1, 0)
        } else seek(target)
    }

    fun seek(position: Long) {
        val now = current.value
        val max = now.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        move(now.chapter, position.coerceIn(0L, max))
    }

    private fun move(index: Int, position: Long) {
        val now = current.value
        if (now.voice == null || index !in now.voice.tracks.indices) return
        if (service?.seek(index, position) != true) {
            publish(now.copy(chapter = index, position = position, duration = if (index == now.chapter) now.duration else 0L))
        }
    }

    fun chapter(index: Int, position: Long = 0L) {
        val now = current.value
        if (now.voice == null || index !in now.voice.tracks.indices) return
        move(index, position.coerceAtLeast(0L))
        if (!current.value.playing) start(current.value)
    }

    fun speed(value: Float) {
        if (!value.isFinite()) return
        val speed = value.coerceIn(0.5f, 3f)
        history.speed = speed
        current.value = current.value.copy(speed = speed)
        service?.setSpeed(speed)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var deadline = 0L
    private val timer = object : Runnable {
        override fun run() {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) {
                sleep(0)
                // Cancel pending automatic resumption even while audio focus is elsewhere.
                pause()
            } else {
                current.value = current.value.copy(sleepMinutes = ((remaining + 59999) / 60000).toInt())
                handler.postDelayed(this, minOf(remaining, 1000L))
            }
        }
    }

    /** -1 stops at the next automatic chapter transition, 0 cancels the timer. */
    fun sleep(minutes: Int) {
        handler.removeCallbacks(timer)
        current.value = current.value.copy(sleepMinutes = minutes.coerceAtLeast(-1))
        if (minutes > 0) {
            deadline = SystemClock.elapsedRealtime() + minutes * 60_000L
            handler.post(timer)
        }
    }

    fun bookmark() {
        service?.snapshot()
        val now = current.value
        if (now.book == null) return
        val mark = Mark(now.chapter, now.position)
        if (mark !in bookmarks.value) {
            saveMarks((bookmarks.value + mark).sortedWith(compareBy(Mark::chapter, Mark::position)))
        }
    }

    fun remove(mark: Mark) = saveMarks(bookmarks.value - mark)

    private fun saveMarks(list: List<Mark>) {
        bookmarks.value = list
        history.saveMarks(current.value, list)
    }

    fun clearError() {
        current.value = current.value.copy(error = null)
    }

    fun forget(bookId: Int) {
        if (current.value.book?.id != bookId) return
        service?.clearQueue()
        sleep(0)
        history.forget()
        bookmarks.value = emptyList()
        publish(Playing(speed = current.value.speed))
    }
}
