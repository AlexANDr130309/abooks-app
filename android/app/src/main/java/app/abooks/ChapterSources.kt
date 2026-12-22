package app.abooks

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** A queue keeps stable track numbers. The local file and signed URL are checked at open time
 * on ExoPlayer's loader thread, including when a download completes during playback. */
@OptIn(UnstableApi::class)
internal class ChapterSources(
    private val context: Context,
    private val book: Book,
    private val voice: Voice,
) {
    private val upstream = DefaultDataSource.Factory(
        context,
        DefaultHttpDataSource.Factory().setUserAgent("ABooks/1.0")
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000),
    )

    private val links = ChapterLinks(book, voice)

    fun items(): List<MediaItem> {
        return voice.tracks.mapIndexed { i, track ->
            val chapter = track.title.takeUnless { it.isBlank() || it.toIntOrNull() != null }
                ?: "Глава ${i + 1}"
            val metadata = MediaMetadata.Builder()
                .setTitle(book.title)
                .setArtist(listOf(book.author, chapter).filter { it.isNotBlank() }.joinToString(" · "))
                .setAlbumTitle(book.title)
                .setTrackNumber(i + 1)
                .setTotalTrackCount(voice.tracks.size)
                .apply { book.coverUrl?.let { setArtworkUri(Uri.parse(it)) } }
                .build()
            val id = "${book.id}/${voice.voiceId}/${track.index}"
            val source = DataSource.Factory { ChapterSource(upstream.createDataSource(), track.index) }
            MediaItem.Builder().setTag(source).setMediaId(id).setUri("abooks://chapter/$id")
                .setMimeType(MimeTypes.AUDIO_MPEG).setMediaMetadata(metadata).build()

        }
    }

    private inner class ChapterSource(
        private val data: DataSource,
        private val number: Int,
    ) : DataSource by data {
        override fun open(dataSpec: DataSpec): Long {
            val file = Downloads.file(context, book.id, voice.voiceId, number)
            val url = links.resolve(number, file)
            return try {
                data.open(dataSpec.withUri(Uri.parse(url)))
            } catch (e: InvalidResponseCodeException) {
                if (e.responseCode != 403 && e.responseCode != 404 && e.responseCode != 410) throw e
                data.close()
                // Changing only the URI preserves Media3's byte offset when resuming mid-chapter.
                data.open(dataSpec.withUri(Uri.parse(links.resolve(number, file, rejected = url))))
            }
        }
    }
}

// Media3 resumption and in-app playback must resolve the same local files and signed URLs.
@OptIn(UnstableApi::class)
internal class ChapterFactory(context: Context) : MediaSource.Factory by DefaultMediaSourceFactory(context) {
    private val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val source = mediaItem.localConfiguration?.tag as DataSource.Factory
        return ProgressiveMediaSource.Factory(source, extractors).createMediaSource(mediaItem)
    }
}

internal class ChapterLinks(
    private val book: Book,
    private var voice: Voice,
    private val manifest: suspend (Book) -> Manifest = Catalog::manifest,
) {
    @Synchronized
    fun resolve(index: Int, file: File, rejected: String? = null): String {
        if (file.isFile && file.length() > 0) return file.toURI().toASCIIString()
        val url = voice.tracks.firstOrNull { it.index == index }?.url
        val expires = voice.expiresAt ?: Long.MAX_VALUE
        if (url != null && url != rejected && expires > System.currentTimeMillis() / 1000L + 30L) return url
        voice = try {
            runBlocking { manifest(book) }.voices.firstOrNull { it.voiceId == voice.voiceId }
                ?: throw IOException("Озвучка больше недоступна")
        } catch (_: InterruptedException) {
            throw InterruptedIOException()
        } catch (e: Exception) {
            throw IOException("Не удалось обновить ссылки на главы", e)
        }
        return voice.tracks.firstOrNull { it.index == index }?.url ?: throw IOException("Глава больше недоступна")
    }
}
