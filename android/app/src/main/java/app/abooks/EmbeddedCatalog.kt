package app.abooks

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import org.json.JSONArray

/** Schema and search normalization are shared with android/scripts/pack_catalog.py. */
internal object EmbeddedCatalog {
    private const val COLUMNS = "id, title, author, narrator, genres, duration, cover, page, cycle, cycle_number, authors, series_id"
    private var opened: SQLiteDatabase? = null

    // Only the first caller unpacks the asset. A killed process leaves an unused
    // .part file, never a partially readable database. App updates replace the DB.
    @Synchronized
    private fun database(context: Context): SQLiteDatabase {
        opened?.let { return it }
        val db = try {
            install(context)
        } catch (e: IOException) {
            throw IOException("Не удалось распаковать каталог. Проверьте свободное место", e)
        } catch (e: SQLiteException) {
            throw IOException("Не удалось открыть каталог", e)
        }
        opened = db
        return db
    }

    private fun install(context: Context): SQLiteDatabase {
        val dir = File(context.noBackupFilesDir, "catalog").apply { mkdirs() }
        @Suppress("DEPRECATION")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val file = File(dir, "$version-v2.sqlite")
        if (!file.exists()) {
            val part = File(dir, "catalog.part")
            try {
                GZIPInputStream(context.assets.open("catalog.abz"), 65536).use { input ->
                    part.outputStream().use { output -> input.copyTo(output, 65536) }
                }
                if (!part.renameTo(file)) throw IOException("Не удалось сохранить каталог")
            } finally {
                part.delete()
            }
        }
        val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        val db = SQLiteDatabase.openDatabase(file.path, null, flags)
        dir.listFiles()?.filter { it != file && it.extension == "sqlite" }?.forEach { it.delete() }
        return db
    }

    fun genres(context: Context) =
        database(context).rawQuery("SELECT slug, title FROM genres ORDER BY rowid", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Genre(cursor.getString(0), cursor.getString(1)))
            }
        }

    private val delimiters = Regex("[^\\p{L}\\p{N}]+")

    internal fun tokens(query: String): List<String> {
        val words = query.lowercase().replace('ё', 'е').split(delimiters).filter(String::isNotBlank)
        return if (words.size >= 2 && words.all { it.length == 1 }) listOf(words.joinToString(""))
        else words
    }

    fun byIds(context: Context, ids: List<Int>): List<Book> = ids.chunked(400).flatMap { batch ->
        database(context).rawQuery(
            "SELECT $COLUMNS FROM books WHERE id IN (${batch.joinToString(",") { "?" }})",
            batch.map(Int::toString).toTypedArray()
        ).use { it.books() }
    }

    fun genreCandidates(context: Context, name: String): List<Book> =
        database(context).rawQuery(
            """SELECT $COLUMNS FROM books
               WHERE genre_id IN (SELECT rowid FROM genres WHERE title = ?)
                 AND (cycle_number IS NULL OR cycle_number = 1)
               ORDER BY rowid LIMIT 100""", arrayOf(name)
        ).use { it.books() }

    fun author(context: Context, name: String): List<Book> =
        database(context).rawQuery(
            "SELECT $COLUMNS FROM books WHERE id IN (SELECT book_id FROM book_authors WHERE author_key = ?) ORDER BY rowid",
            arrayOf(catalogIdentity(name))
        ).use { it.books() }

    fun series(context: Context, book: Book): List<Book> {
        val db = database(context)
        val id = db.rawQuery("SELECT series_id FROM books WHERE id = ?", arrayOf(book.id.toString()))
            .use { if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) else book.seriesId }
        val matches = if (id != null) {
            db.rawQuery("SELECT $COLUMNS FROM books WHERE series_id = ? ORDER BY rowid",
                arrayOf(id.toString())).use { it.books() }
        } else {
            book.authors.flatMap { author(context, it) }
                .filter { it.cycle.isNotBlank() && catalogIdentity(it.cycle) == catalogIdentity(book.cycle) }
        }
        return (matches + book).distinctBy { it.id }
    }

    fun withRelationships(context: Context, books: List<Book>): List<Book> {
        if (books.isEmpty()) return books
        val db = database(context)
        val placeholders = books.joinToString(",") { "?" }
        val metadata = db.rawQuery(
            "SELECT $COLUMNS FROM books WHERE id IN ($placeholders)",
            books.map { it.id.toString() }.toTypedArray()
        ).use { it.books().associateBy(Book::id) }
        return books.map { book ->
            metadata[book.id]?.let { local ->
                book.copy(cycle = book.cycle.ifBlank { local.cycle }, cycleNumber = book.cycleNumber ?: local.cycleNumber,
                    authors = book.authors.ifEmpty { local.authors }, seriesId = local.seriesId)
            } ?: book
        }
    }

    suspend fun search(context: Context, query: String, genre: String?, offset: Int): Results {
        val words = tokens(query)
        if (query.isNotBlank() && words.isEmpty()) return Results(emptyList(), 0)
        val db = database(context)
        return suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            continuation.resumeWith(runCatching { db.page(words, genre, offset, signal) })
        }
    }

    private fun SQLiteDatabase.page(
        words: List<String>, genre: String?, offset: Int, signal: CancellationSignal
    ): Results {
        val conditions = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (genre != null) {
            conditions += "genre_id = (SELECT rowid FROM genres WHERE slug = ?)"
            args += genre
        }
        // Test the most selective words first. Bind all text as parameters.
        for (word in words.distinct().sortedByDescending(String::length)) {
            conditions += "instr(words, ?) > 0"
            args += word
        }
        val where = if (conditions.isEmpty()) "" else "WHERE " + conditions.joinToString(" AND ")
        val columns = COLUMNS
        val total: Int
        val sql: String
        if (words.isEmpty()) {
            total = rawQuery("SELECT count(*) FROM books $where", args.toTypedArray(), signal)
                .use { it.moveToFirst(); it.getInt(0) }
            sql = "SELECT $columns FROM books $where ORDER BY rowid LIMIT $PAGE_SIZE OFFSET $offset"
        } else {
            // Search once. The cursor holds only row IDs, even for very broad queries.
            // Prefer a title starting with the input phrase, then its other occurrences.
            val order = "CASE instr(words, ?) WHEN 1 THEN 0 WHEN 0 THEN 2 ELSE 1 END, rowid"
            val phrase = words.joinToString(" ")
            args += phrase
            val matches = "SELECT rowid FROM books $where ORDER BY $order"
            val ids = rawQuery(matches, args.toTypedArray(), signal).use { cursor ->
                total = cursor.count
                if (offset >= total) return Results(emptyList(), total)
                cursor.moveToPosition(offset - 1)
                buildList {
                    while (size < PAGE_SIZE && cursor.moveToNext()) add(cursor.getLong(0))
                }
            }
            // Keep the search ranking when fetching just this page of metadata.
            args.clear()
            args += phrase
            sql = "SELECT $columns FROM books WHERE rowid IN (${ids.joinToString()}) ORDER BY $order"
        }
        val books = rawQuery(sql, args.toTypedArray(), signal).use { it.books() }
        return Results(books, total)
    }

    private fun Cursor.books(): List<Book> = buildList {
        while (moveToNext()) {
            add(Book(
                id = getInt(0), title = getString(1),
                author = getString(2), narrator = getString(3),
                genre = getString(4), durationSec = getInt(5),
                coverUrl = getString(6), pageUrl = getString(7), cycle = getString(8),
                cycleNumber = if (isNull(9)) null else getInt(9),
                authors = JSONArray(getString(10)).strings(),
                seriesId = if (isNull(11)) null else getInt(11)
            ))
        }
    }
}
