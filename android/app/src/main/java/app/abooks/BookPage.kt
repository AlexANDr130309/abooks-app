package app.abooks

import org.json.JSONArray
import org.json.JSONException
import org.jsoup.Jsoup
import java.util.Base64

/** Native equivalent of src/source/bazaParser.ts for installations without a server. */
internal object BookPage {
    private const val PLAYER = "Z83UhncLHApBrM7GvdqT4tNWRjemgak9oVzwK1PXDfY5bQOSlsF26yi0JCIuxE+/="
    private const val BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/="
    private val playlist = Regex("""strDecode\(\s*["']([^"']+)["']\s*\)""")
    private val expiry = Regex("""/a/[0-9a-fA-F]+/(\d{10})/""")
    private val prefix = Regex("^Прежде чем скачать аудиокнигу.*?описание:\\s*", RegexOption.IGNORE_CASE)

    fun parse(book: Book, html: String): Manifest {
        val document = Jsoup.parse(html, book.pageUrl)
        val description = document.selectFirst(".short-text")?.text().orEmpty()
            .replace(prefix, "").trim().take(1000)
        val buttons = document.select("[data-voice]")
        val voices = buildList {
            for (script in document.select("script")) {
                val raw = playlist.find(script.data())?.groupValues?.get(1) ?: continue
                val section = script.closest("section[id^=content-tab]")
                val button = section?.selectFirst("[data-voice]") ?: buttons.getOrNull(size)
                val id = button?.attr("data-voice")?.toIntOrNull()
                    ?: section?.id()?.removePrefix("content-tab")?.toIntOrNull()
                    ?: size + 1
                val tracks = decode(raw)
                if (tracks.isEmpty()) continue
                val narrator = section?.wholeText()?.substringAfter("Озвучивает:", "")
                    ?.trim()?.lineSequence()?.firstOrNull().orEmpty().ifBlank { book.narrator }
                val expiresAt = tracks.asSequence().mapNotNull {
                    expiry.find(it.url)?.groupValues?.get(1)?.toLong()
                }.minOrNull()
                add(Voice(id, narrator, tracks, expiresAt))
            }
        }.distinctBy { it.voiceId }
        return Manifest(book.copy(description = description.ifEmpty { book.description }), voices)
    }

    private fun decode(raw: String): List<Track> {
        val encoded = buildString(raw.length) {
            for (char in raw) {
                val index = PLAYER.indexOf(char)
                if (index >= 0) append(BASE64[index])
            }
        }
        val items = try {
            JSONArray(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8))
        } catch (_: IllegalArgumentException) {
            return emptyList()
        } catch (_: JSONException) {
            return emptyList()
        }
        return buildList {
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val url = audioUrl(item.text("file")) ?: continue
                val index = size + 1
                add(Track(index, item.text("title").ifBlank { index.toString() }, url))
            }
        }
    }
}
