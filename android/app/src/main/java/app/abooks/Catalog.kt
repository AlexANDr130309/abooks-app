package app.abooks

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal const val PAGE_SIZE = 24

object Catalog {
    private val apiBase = BuildConfig.API_BASE_URL.trimEnd('/')
    private val client = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

    suspend fun search(
        context: Context, query: String, genre: String?, offset: Int
    ): Results = withContext(Dispatchers.IO) {
        val text = query.trim().take(200)
        val start = offset.coerceAtLeast(0)
        val slug = genre?.takeIf { it.isNotBlank() }
        if (apiBase.isEmpty()) return@withContext EmbeddedCatalog.search(context, text, slug, start)
        val url = "$apiBase/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", text)
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("offset", start.toString())
        if (slug != null) url.addQueryParameter("genre", slug)
        val result = api(url.build()) { root ->
            Results(root.getJSONArray("items").objects { it.toBook() }, root.getInt("total"))
        }
        result.copy(items = EmbeddedCatalog.withRelationships(context, result.items))
    }

    suspend fun author(context: Context, name: String): List<Book> = withContext(Dispatchers.IO) {
        EmbeddedCatalog.author(context, name)
    }

    suspend fun series(context: Context, book: Book): List<Book> = withContext(Dispatchers.IO) {
        EmbeddedCatalog.series(context, book)
    }

    suspend fun withRelationships(context: Context, books: List<Book>): List<Book> = withContext(Dispatchers.IO) {
        books.chunked(400).flatMap { EmbeddedCatalog.withRelationships(context, it) }
    }

    suspend fun genres(context: Context): List<Genre> = withContext(Dispatchers.IO) {
        if (apiBase.isEmpty()) return@withContext EmbeddedCatalog.genres(context)
        api("$apiBase/api/genres".toHttpUrl()) { root ->
            root.getJSONArray("items").objects { Genre(it.getString("slug"), it.getString("title")) }
        }
    }

    suspend fun manifest(book: Book): Manifest = withContext(Dispatchers.IO) {
        val result = if (apiBase.isEmpty()) {
            val url = book.pageUrl.toHttpUrlOrNull()
            if (url == null || !url.isHttps || url.host != "baza-knig.top") {
                throw IOException("Не удалось найти страницу книги")
            }
            val request = Request.Builder().url(url)
                .header("Accept", "text/html")
                .header("Accept-Language", "ru-RU,ru;q=0.9")
                .build()
            BookPage.parse(book, fetch(request))
        } else {
            api("$apiBase/api/books/${book.id}/manifest".toHttpUrl(), ::parseManifest).let { manifest ->
                manifest.copy(book = manifest.book.copy(seriesId = book.seriesId,
                    cycle = manifest.book.cycle.ifBlank { book.cycle },
                    cycleNumber = manifest.book.cycleNumber ?: book.cycleNumber))
            }
        }
        if (result.voices.isEmpty()) throw IOException("У этой книги нет доступных аудиозаписей")
        result
    }

    private suspend fun <T> api(url: HttpUrl, parse: (JSONObject) -> T): T {
        val request = Request.Builder().url(url).header("Accept", "application/json")
        if (BuildConfig.API_KEY.isNotEmpty()) {
            request.header("Authorization", "Bearer ${BuildConfig.API_KEY}")
        }
        return try {
            parse(JSONObject(fetch(request.build())))
        } catch (e: JSONException) {
            throw IOException("Сервер вернул неполные данные", e)
        }
    }

    private suspend fun fetch(request: Request): String {
        repeat(2) { attempt ->
            try {
                return suspendCancellableCoroutine { continuation ->
                    val call = client.newCall(request)
                    continuation.invokeOnCancellation { call.cancel() }
                    continuation.resumeWith(runCatching {
                        call.execute().use { response ->
                            if (!response.isSuccessful) throw HttpFailure(response.code)
                            response.body?.string().orEmpty()
                        }
                    })
                }
            } catch (e: IOException) {
                if (e is HttpFailure && (e.code < 500 || attempt > 0)) throw e
                if (attempt > 0) throw IOException("Не удалось подключиться. Проверьте интернет", e)
                delay(500)
            }
        }
        error("Нет ответа")
    }

    private class HttpFailure(val code: Int) : IOException(when (code) {
        401, 403 -> "Источник ограничил доступ"
        404, 410 -> "Книга больше недоступна"
        429 -> "Слишком много запросов. Попробуйте позже"
        else -> "Сервис временно недоступен ($code)"
    })

    internal fun parseManifest(root: JSONObject): Manifest {
        val book = root.getJSONObject("book").toBook()
        val voices = root.getJSONArray("voices").objects { voice ->
            val tracks = voice.getJSONArray("tracks").objects { track ->
                val index = track.getInt("index")
                val url = audioUrl(track.getString("url"))
                    ?: throw JSONException("Invalid track URL")
                Track(index, track.text("title").ifBlank { index.toString() }, url)
            }
            Voice(
                voice.getInt("voiceId"),
                voice.text("narrator").ifBlank { book.narrator },
                tracks,
                voice.optLong("expiresAt").takeIf { it > 0 }
            )
        }.filter { it.tracks.isNotEmpty() }
        return Manifest(book, voices)
    }

    private fun JSONObject.toBook() = Book(
        id = getInt("id"),
        title = getString("title"),
        author = text("author"),
        narrator = text("narrator"),
        genre = text("genres"),
        durationSec = optInt("durationSec"),
        coverUrl = text("coverUrl").takeIf(String::isNotBlank),
        description = text("description"),
        pageUrl = text("pageUrl"),
        cycle = text("cycle"),
        cycleNumber = optInt("cycleNumber").takeIf { it > 0 },
        authors = optJSONArray("authors")?.strings() ?: text("author").split(",").map { it.trim() }.filter { it.isNotBlank() }
    )

    private fun <T> JSONArray.objects(read: (JSONObject) -> T): List<T> =
        List(length()) { i -> read(getJSONObject(i)) }
}

internal fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key).trim()

internal fun audioUrl(value: String): String? =
    value.toHttpUrlOrNull()?.newBuilder()?.scheme("https")?.build()?.toString()
