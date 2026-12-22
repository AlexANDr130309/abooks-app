package app.abooks

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import androidx.annotation.Keep
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class Download(
    val progress: Float = 0f,
    val complete: Boolean = false,
    val active: Boolean = false,
    val error: String? = null,
    val voiceId: Int
)

private const val DOWNLOADS = "audiobooks"
private const val BOOK_ID = "book"
private const val ERROR = "error"

private fun directory(context: Context, id: Int) = File(context.noBackupFilesDir, "$DOWNLOADS/$id")
private fun planFile(context: Context, id: Int) = AtomicFile(File(directory(context, id), "plan.json"))

// Retain this snapshot separately from the reader's current choice of narrator.
private data class Plan(val book: Book, val voice: Voice, val workId: UUID) {
    fun save(context: Context) {
        val json = JSONObject().put("book", book.toJson()).put("voice", voice.toJson())
            .put("work", workId.toString())
        val file = planFile(context, book.id)
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    companion object {
        fun read(context: Context, id: Int): Plan {
            val json = JSONObject(planFile(context, id).readFully().decodeToString())
            return Plan(
                parseBook(json.getJSONObject("book")), parseVoice(json.getJSONObject("voice")),
                UUID.fromString(json.getString("work"))
            )
        }
    }
}

object Downloads {
    private lateinit var app: Context
    private val manager get() = WorkManager.getInstance(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commands = Mutex()
    private val initialized = CompletableDeferred<Unit>()
    private val locks = ConcurrentHashMap<Int, Mutex>()
    internal suspend fun lock(id: Int): Mutex {
        initialized.await()
        return locks.computeIfAbsent(id) { Mutex() }
    }

    private data class Entry(val workId: UUID, val download: Download)
    private val entries = MutableStateFlow<Map<Int, Entry>>(emptyMap())
    private val current = MutableStateFlow<Map<Int, Download>>(emptyMap())
    val state: StateFlow<Map<Int, Download>> = current

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        command {
            try {
                File(app.noBackupFilesDir, DOWNLOADS).listFiles()?.forEach { dir ->
                    val id = dir.name.toIntOrNull() ?: return@forEach
                    runCatching { register(Plan.read(app, id)) }
                }
            } finally {
                initialized.complete(Unit)
            }
        }
        scope.launch {
            // WorkManager owns the queue, including jobs paused from the notification.
            combine(entries, manager.getWorkInfosByTagFlow(DOWNLOADS)) { stored, jobs ->
                val byId = jobs.associateBy { it.id }
                stored.mapValues { (_, entry) ->
                    val work = byId[entry.workId]
                    entry.download.copy(
                        active = work?.state?.isFinished == false,
                        error = entry.download.error ?: work?.outputData?.getString(ERROR)
                    )
                }
            }.collect { current.value = it }
        }
    }

    private fun register(plan: Plan) {
        val (book, voice, workId) = plan
        val done = voice.tracks.count { file(app, book.id, voice.voiceId, it.index).length() > 0 }
        val count = voice.tracks.size
        val download = Download(
            progress = done.toFloat() / count.coerceAtLeast(1),
            complete = done == count && count > 0,
            voiceId = voice.voiceId
        )
        entries.update { it + (book.id to Entry(workId, download)) }
    }

    // Serialize taps without blocking the main thread on disk or WorkManager operations.
    private fun command(id: Int? = null, action: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            commands.withLock {
                try {
                    withContext(Dispatchers.IO) { action() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (id != null) change(id) { it.copy(error = "Не удалось изменить загрузку") }
                }
            }
        }
    }

    private fun change(id: Int, update: (Download) -> Download) {
        entries.update { map ->
            val old = map[id] ?: return@update map
            map + (id to old.copy(download = update(old.download)))
        }
    }

    internal fun progress(id: Int, fraction: Float, done: Boolean = false) =
        change(id) { it.copy(progress = fraction.coerceIn(0f, 1f), complete = done) }

    fun file(context: Context, bookId: Int, voiceId: Int, index: Int) =
        File(directory(context, bookId), "$voiceId/$index.mp3")

    fun start(book: Book, voice: Voice) {
        if (voice.tracks.isEmpty() || state.value[book.id]?.active == true) return
        Shelf.saveVoice(book, voice)
        command(book.id) { enqueue(book.id) { Plan(book, voice, it) } }
    }

    fun resume(bookId: Int) = command(bookId) {
        enqueue(bookId) { Plan.read(app, bookId).copy(workId = it) }
    }

    private suspend fun enqueue(id: Int, createPlan: (UUID) -> Plan) {
        val name = "$DOWNLOADS/$id"
        if (manager.getWorkInfosForUniqueWork(name).get().any { !it.state.isFinished }) return
        val request = OneTimeWorkRequestBuilder<BookDownloadWorker>()
            .setInputData(workDataOf(BOOK_ID to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(DOWNLOADS)
            .build()
        lock(id).withLock {
            val plan = createPlan(request.id)
            val previous = entries.value[id]?.download
            if (previous != null && previous.voiceId != plan.voice.voiceId) return
            register(plan)
            plan.save(app)
            manager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request).result.get()
        }
    }

    fun cancel(bookId: Int) = command(bookId) {
        manager.cancelUniqueWork("$DOWNLOADS/$bookId").result.get()
    }

    fun remove(bookId: Int, finishedVoice: Int? = null) = command(bookId) {
        if (finishedVoice != null && entries.value[bookId]?.download?.voiceId != finishedVoice) return@command
        manager.cancelUniqueWork("$DOWNLOADS/$bookId").result.get()
        lock(bookId).withLock {
            if (!directory(app, bookId).deleteRecursively()) throw IOException()
            entries.update { it - bookId }
        }
    }
}

@Keep
class BookDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val bookId = inputData.getInt(BOOK_ID, -1)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        Downloads.lock(bookId).withLock {
            try {
                val plan = Plan.read(applicationContext, bookId)
                if (plan.workId != id || plan.voice.tracks.isEmpty()) return@withLock Result.failure()
                transfer(plan)
                Downloads.progress(bookId, 1f, done = true)
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val message = when {
                    applicationContext.noBackupFilesDir.usableSpace < 1024 * 1024 -> "Недостаточно места"
                    e is IOException && runAttemptCount < 4 -> return@withLock Result.retry()
                    else -> "Не удалось скачать книгу. Попробуйте ещё раз"
                }
                Result.failure(workDataOf(ERROR to message))
            }
        }
    }

    private suspend fun transfer(plan: Plan) {
        val (book, initial) = plan
        var voice = initial
        val count = initial.tracks.size
        suspend fun refresh(): Voice {
            val updated = Catalog.manifest(book).voices.firstOrNull { it.voiceId == initial.voiceId }
            if (updated == null || updated.tracks.map { it.index } != initial.tracks.map { it.index }) {
                throw IOException("Изменился список глав")
            }
            plan.copy(voice = updated).save(applicationContext)
            return updated
        }

        showProgress(book.title, 0)
        var lastUpdate = 0L
        for ((position, track) in initial.tracks.withIndex()) {
            currentCoroutineContext().ensureActive()
            val target = Downloads.file(applicationContext, bookId, initial.voiceId, track.index)
            if (target.length() > 0) continue
            if ((voice.expiresAt ?: Long.MAX_VALUE) <= System.currentTimeMillis() / 1000 + 60) {
                voice = refresh()
            }
            for (attempt in 0..1) {
                try {
                    downloadTrack(client, voice.tracks[position].url, target) { fraction ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUpdate >= 1000) {
                            lastUpdate = now
                            val total = (position + fraction) / count
                            Downloads.progress(bookId, total)
                            showProgress(book.title, (total * 100).toInt().coerceAtMost(99))
                        }
                    }
                    break
                } catch (e: RefreshRequired) {
                    if (attempt > 0) throw e
                    voice = refresh()
                }
            }
            Downloads.progress(bookId, (position + 1f) / count)
        }
    }

    private suspend fun showProgress(title: String, percent: Int) {
        val app = applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(
            NotificationChannel(DOWNLOADS, "Загрузка книг", NotificationManager.IMPORTANCE_LOW)
        )
        val pause = WorkManager.getInstance(app).createCancelPendingIntent(id)
        val notification = Notification.Builder(app, DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText("Загрузка книги · $percent%")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, false)
            .addAction(Notification.Action.Builder(null, "Пауза", pause).build())
            .apply {
                app.packageManager.getLaunchIntentForPackage(app.packageName)?.let { intent ->
                    setContentIntent(PendingIntent.getActivity(app, 0, intent, PendingIntent.FLAG_IMMUTABLE))
                }
            }.build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        setForeground(ForegroundInfo(1_000_000 + bookId, notification, type))
    }

    companion object {
        private val client = OkHttpClient.Builder().readTimeout(45, TimeUnit.SECONDS).build()
    }
}
