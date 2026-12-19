package app.abooks

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal class RefreshRequired : IOException()

private val rangeHeader = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)

/** Expose a file to the player only when its entire response has been verified. */
internal suspend fun downloadTrack(
    client: OkHttpClient,
    url: String,
    target: File,
    progress: suspend (Float) -> Unit = {}
) {
    val part = File(target.path + ".part")
    val validator = File(target.path + ".validator")
    val offset = part.length()
    val request = Request.Builder()
        .url(url)
        .header("Accept-Encoding", "identity")
        .apply {
            if (offset > 0) {
                header("Range", "bytes=$offset-")
                if (validator.exists()) header("If-Range", validator.readText())
            }
        }
        .build()
    val call = client.newCall(request)
    coroutineScope {
        // Interrupt a blocked socket read as soon as WorkManager stops this job.
        val transfer = async(Dispatchers.IO) {
            call.execute().use { response ->
                val append = when (response.code) {
                    200 -> false // If-Range mismatch or server ignores Range
                    206 -> true
                    403, 404, 410 -> throw RefreshRequired()
                    416 -> {
                        Files.deleteIfExists(part.toPath())
                        throw IOException("Не удалось продолжить файл")
                    }
                    else -> throw IOException("Ошибка загрузки: HTTP ${response.code}")
                }
                val body = response.body ?: throw EOFException()
                val type = body.contentType()
                if (type?.type == "text" || type?.subtype == "json") {
                    throw IOException("Сервер не вернул аудио")
                }
                val expected = if (append) {
                    val range = rangeHeader.matchEntire(response.header("Content-Range").orEmpty())
                    val (start, end, size) = range?.destructured ?: throw IOException("Нет диапазона файла")
                    if (start.toLong() != offset || end.toLong() != size.toLong() - 1) {
                        Files.deleteIfExists(part.toPath())
                        throw IOException("Диапазон файла изменился")
                    }
                    size.toLong()
                } else body.contentLength()
                val tag = response.header("ETag")?.takeUnless { it.startsWith("W/") }
                    ?: response.header("Last-Modified")
                var written = if (append) offset else 0L
                part.parentFile?.mkdirs()
                java.io.FileOutputStream(part, append).use { output ->
                    if (tag != null) validator.writeText(tag)
                    else if (!append) Files.deleteIfExists(validator.toPath())
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        written += count
                        if (expected > 0) progress(written.toFloat() / expected)
                    }
                }
                if (written == 0L || expected >= 0 && written != expected) {
                    throw EOFException("Получен неполный файл")
                }
                currentCoroutineContext().ensureActive()
                Files.move(part.toPath(), target.toPath(), ATOMIC_MOVE)
                validator.delete()
            }
        }
        try {
            transfer.await()
        } finally {
            call.cancel()
        }
    }
}
