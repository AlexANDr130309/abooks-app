package app.abooks

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream

/** Schema and search normalization are shared with android/scripts/pack_catalog.py. */
internal object EmbeddedCatalog {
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
        val file = File(dir, "$version.sqlite")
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
        val columns = "id, title, author, narrator, genres, duration, cover, page, cycle"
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
        val books = rawQuery(sql, args.toTypedArray(), signal).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Book(
                        id = cursor.getInt(0), title = cursor.getString(1),
                        author = cursor.getString(2), narrator = cursor.getString(3),
                        genre = cursor.getString(4), durationSec = cursor.getInt(5),
                        coverUrl = cursor.getString(6), pageUrl = cursor.getString(7),
                        cycle = cursor.getString(8)
                    ))
                }
            }
        }
        return Results(books, total)
    }
}
