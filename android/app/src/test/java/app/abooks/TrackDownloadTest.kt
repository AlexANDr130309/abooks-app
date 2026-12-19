package app.abooks

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class TrackDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val url = "https://cdn.example/track.mp3"
    private val target get() = File(folder.root, "1.mp3")
    private val part get() = File(folder.root, "1.mp3.part")
    private val validator get() = File(folder.root, "1.mp3.validator")

    private fun server(code: Int, bytes: String, range: String? = null, check: (Request) -> Unit = {}) =
        OkHttpClient.Builder().addInterceptor {
            check(it.request())
            Response.Builder().request(it.request())
                .protocol(Protocol.HTTP_1_1).code(code).message("Test")
                .apply { range?.let { header("Content-Range", it) } }
                .body(bytes.toResponseBody()).build()
        }.build()

    @Test fun resumesAndPublishesOnlyWhenComplete() = runBlocking {
        part.writeText("abc")
        validator.writeText("\"tag\"")
        val client = server(206, "def", "bytes 3-5/6") {
            assertEquals("bytes=3-", it.header("Range"))
            assertEquals("\"tag\"", it.header("If-Range"))
            assertNull(it.header("Authorization"))
        }
        downloadTrack(client, url, target) { assertFalse(target.exists()) }
        assertEquals("abcdef", target.readText())
        assertFalse(part.exists())
        assertFalse(validator.exists())
    }

    @Test fun restartsIfRangeIgnored() = runBlocking {
        part.writeText("stale")
        downloadTrack(server(200, "new"), url, target)
        assertEquals("new", target.readText())
    }

    @Test fun rejectedUrlKeepsPartialFile() {
        for (code in listOf(403, 404, 410)) {
            part.writeText("ab")
            assertThrows(RefreshRequired::class.java) {
                runBlocking { downloadTrack(server(code, ""), url, target) }
            }
            assertEquals("ab", part.readText())
            assertFalse(target.exists())
        }
    }

    @Test fun rejectsMisalignedAndShortRanges() {
        for (header in listOf("bytes 1-3/4", "bytes 2-4/5")) {
            part.writeText("ab")
            assertThrows(IOException::class.java) {
                runBlocking { downloadTrack(server(206, "cd", header), url, target) }
            }
            assertFalse(target.exists())
        }
    }
}
