package app.abooks

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.ln

internal object Listening {
    val revision = MutableStateFlow(0)
    private fun prefs(context: Context) = context.getSharedPreferences("listened", Context.MODE_PRIVATE)

    fun record(context: Context, book: Book, elapsed: Long) {
        if (elapsed <= 0) return
        val data = prefs(context)
        val key = book.id.toString()
        val previous = data.getLong(key, 0)
        val total = previous + elapsed
        data.edit().putLong(key, total).apply()
        if (previous / 60000 != total / 60000) revision.value++
    }

    fun finish(context: Context, book: Book) {
        prefs(context).edit().putBoolean("done:${book.id}", true).apply()
        revision.value++
    }

    suspend fun recommendations(context: Context, library: Library): List<Book> = withContext(Dispatchers.IO) {
        val history = prefs(context).all
        val progress = PlaybackHistory(context).previousProgress()
        val ids = (history.keys.mapNotNull { it.substringAfter(':').toIntOrNull() } + progress.keys).distinct()
        if (ids.isEmpty()) return@withContext emptyList()
        val known = (library.books + library.later).associateBy(Book::id)
        // Old library entries can lack author or genre metadata. Prefer the bundled catalog.
        val listened = known + EmbeddedCatalog.byIds(context, ids).associateBy(Book::id)
        val weights = listened.values.associateWith { book ->
            val seconds = ((history[book.id.toString()] as? Long) ?: 0L) / 1000
            val finished = history["done:${book.id}"] == true
            when {
                finished -> 7.0
                seconds >= 60 -> 1.0 + ln(seconds.coerceAtMost(14400) / 60.0)
                book.id in progress -> 1.0 + 2.0 * progress.getValue(book.id)
                else -> 0.0
            }
        }.filterValues { it > 0 }
        if (weights.isEmpty()) return@withContext emptyList()
        val profile = Interests(weights)
        val candidates = buildList {
            profile.authors.keys.take(5).forEach { addAll(EmbeddedCatalog.author(context, it)) }
            profile.genres.keys.take(4).forEach { addAll(EmbeddedCatalog.genreCandidates(context, it)) }
        }
        profile.choose(candidates, listened.values)
    }
}

internal class Interests(private val weights: Map<Book, Double>) {
    private fun genresOf(book: Book) = book.genre.split('/').map { it.trim() }.filter { it.isNotBlank() }
    private fun totals(keys: (Book) -> List<String>): Map<String, Double> {
        val scores = mutableMapOf<String, Double>()
        weights.forEach { (book, weight) ->
            val names = keys(book).distinct()
            for (name in names) scores[name] = (scores[name] ?: 0.0) + weight / names.size
        }
        return scores.entries.sortedByDescending { it.value }.associate { it.toPair() }
    }

    val authors = totals { book ->
        book.authors.ifEmpty { listOf(book.author) }.map(::catalogIdentity).filter(String::isNotBlank)
    }
    val genres = totals(::genresOf)
    private fun identity(book: Book) = catalogIdentity(book.author + " " + book.title)

    fun choose(candidates: List<Book>, known: Collection<Book>): List<Book> {
        val excluded = known.mapTo(mutableSetOf(), ::identity)
        val excludedIds = known.mapTo(mutableSetOf(), Book::id)
        val series = mutableSetOf<String>()
        val counts = mutableMapOf<String, Int>()
        val ranked = candidates.distinctBy(Book::id)
            .filterNot { it.id in excludedIds }
            .filter { it.cycleNumber == null || it.cycleNumber == 1 }
            .map { book ->
                val author = book.authors.maxOfOrNull { authors[catalogIdentity(it)] ?: 0.0 } ?: 0.0
                val genre = genresOf(book).maxOfOrNull { genres[it] ?: 0.0 } ?: 0.0
                book to (author * 1.5 + genre)
            }.filter { it.second > 0 }.sortedByDescending { it.second }
        return buildList {
            for ((book, _) in ranked) {
                val author = catalogIdentity(book.author)
                if (counts.getOrDefault(author, 0) >= 3 || !excluded.add(identity(book))) continue
                if (book.cycle.isNotBlank() && !series.add(book.seriesKey())) continue
                add(book)
                counts[author] = counts.getOrDefault(author, 0) + 1
                if (size == 10) break
            }
        }
    }
}
