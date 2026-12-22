package app.abooks

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class Book(
    val id: Int,
    val title: String,
    val author: String = "",
    val narrator: String = "",
    val genre: String = "",
    val durationSec: Int = 0,
    val coverUrl: String? = null,
    val description: String = "",
    val pageUrl: String = "",
    val cycle: String = "",
    val cycleNumber: Int? = null,
    val authors: List<String> = author.split(",").map { it.trim() }.filter { it.isNotBlank() },
    val seriesId: Int? = null,
)
data class Track(val index: Int, val title: String, val url: String)
data class Voice(val voiceId: Int, val narrator: String, val tracks: List<Track>, val expiresAt: Long? = null)
data class Manifest(val book: Book, val voices: List<Voice>)
data class Genre(val slug: String, val title: String)
data class Results(val items: List<Book>, val total: Int)

fun Book.toJson(): JSONObject = JSONObject()
    .put("id", id).put("title", title).put("author", author).put("narrator", narrator)
    .put("genre", genre).put("durationSec", durationSec).put("coverUrl", coverUrl)
    .put("description", description).put("pageUrl", pageUrl).put("cycle", cycle)
    .put("cycleNumber", cycleNumber ?: JSONObject.NULL)
    .put("authors", JSONArray(authors))
    .put("seriesId", seriesId ?: JSONObject.NULL)

fun parseBook(json: JSONObject) = with(json) {
    val author = optString("author")
    val oldCycle = optString("cycle")
    val legacy = if (!has("cycleNumber")) Regex("^(.*) · (\\d+)$").matchEntire(oldCycle) else null
    Book(getInt("id"), getString("title"), optString("author"), optString("narrator"),
        optString("genre"), optInt("durationSec"), optString("coverUrl").takeUnless { isNull("coverUrl") },
        optString("description"), optString("pageUrl"), legacy?.groupValues?.get(1) ?: oldCycle,
        legacy?.groupValues?.get(2)?.toIntOrNull() ?: optInt("cycleNumber").takeIf { it > 0 },
        optJSONArray("authors")?.strings() ?: author.split(",").map { it.trim() }.filter { it.isNotBlank() },
        optInt("seriesId").takeIf { it > 0 })
}

internal fun JSONArray.strings() = List(length()) { optString(it).trim() }.filter { it.isNotBlank() }

fun Voice.toJson(): JSONObject = JSONObject()
    .put("voiceId", voiceId).put("narrator", narrator).put("expiresAt", expiresAt)
    .put("tracks", JSONArray().also { out ->
        tracks.forEach { out.put(JSONObject().put("index", it.index).put("title", it.title).put("url", it.url)) }
    })

fun parseVoice(json: JSONObject) = with(json) {
    val items = getJSONArray("tracks")
    Voice(getInt("voiceId"), optString("narrator"), List(items.length()) {
        val track = items.getJSONObject(it)
        Track(track.getInt("index"), track.getString("title"), track.getString("url"))
    }, if (isNull("expiresAt")) null else getLong("expiresAt"))
}

class ABooks : Application(), androidx.work.Configuration.Provider {
    override val workManagerConfiguration by lazy { androidx.work.Configuration.Builder().build() }

    override fun onCreate() {
        super.onCreate()
        Shelf.init(this)
        Downloads.init(this)
        Playback.init(this)
    }
}

data class Library(val books: List<Book> = emptyList(), val later: List<Book> = emptyList()) {
    fun contains(id: Int) = books.any { it.id == id }
    fun saved(id: Int) = later.any { it.id == id }
}

/** Keep playlists separate so browsing the library doesn't parse thousands of track URLs. */
object Shelf {
    private lateinit var prefs: SharedPreferences
    private lateinit var playlists: SharedPreferences
    private val current = MutableStateFlow(Library())
    val state: StateFlow<Library> = current
    val theme = MutableStateFlow("system")

    fun init(context: Context) {
        prefs = context.getSharedPreferences("shelf", Context.MODE_PRIVATE)
        playlists = context.getSharedPreferences("playlists", Context.MODE_PRIVATE)
        fun list(key: String) = prefs.getString(key, "").orEmpty().split(',')
            .mapNotNull { id -> prefs.getString("book:$id", null)?.let { parseBook(JSONObject(it)) } }
        current.value = Library(list("library"), list("later"))
        theme.value = prefs.getString("theme", "system") ?: "system"
    }

    fun setTheme(value: String) {
        prefs.edit().putString("theme", value).apply()
        theme.value = value
    }

    fun book(id: Int) = current.value.let { s ->
        s.books.find { it.id == id } ?: s.later.find { it.id == id }
    }

    private fun store(book: Book, library: Library) {
        val edit = prefs.edit()
            .putString("library", library.books.joinToString(",") { it.id.toString() })
            .putString("later", library.later.joinToString(",") { it.id.toString() })
        if (library.contains(book.id) || library.saved(book.id)) {
            edit.putString("book:${book.id}", book.toJson().toString())
        } else edit.remove("book:${book.id}")
        edit.apply()
        current.value = library
    }

    @Synchronized fun add(book: Book) {
        val old = current.value
        store(book, Library(listOf(book) + old.books.filterNot { it.id == book.id },
            old.later.filterNot { it.id == book.id }))
    }

    @Synchronized fun later(book: Book) {
        val old = current.value
        val list = if (old.saved(book.id)) old.later.filterNot { it.id == book.id }
                   else listOf(book) + old.later
        store(book, old.copy(later = list))
    }

    @Synchronized fun remove(book: Book) {
        val old = current.value
        store(book, Library(old.books.filterNot { it.id == book.id }, old.later.filterNot { it.id == book.id }))
        playlists.edit().remove(book.id.toString()).apply()
    }

    fun voices(id: Int): List<Voice> {
        val array = JSONArray(playlists.getString(id.toString(), "[]"))
        return List(array.length()) { parseVoice(array.getJSONObject(it)) }
    }

    fun voice(id: Int) = voices(id).firstOrNull()

    @Synchronized fun saveVoice(book: Book, voice: Voice) {
        val array = JSONArray().put(voice.toJson())
        voices(book.id).filterNot { it.voiceId == voice.voiceId }.forEach { array.put(it.toJson()) }
        playlists.edit().putString(book.id.toString(), array.toString()).apply()
        add(book)
    }
}
