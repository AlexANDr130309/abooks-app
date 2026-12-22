package app.abooks

import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.content.IntentCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService(), Player.Listener {
    companion object {
        const val START = "app.abooks.START_PLAYBACK"
        private const val CHANNEL = "playback"
        private const val NOTIFICATION_ID = 101
    }

    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private lateinit var openPlayer: PendingIntent
    private var loaded: Voice? = null
    private var configuring = false
    private val handler = Handler(Looper.getMainLooper())
    private var lastSave = 0L
    private var listeningSince = 0L
    private var listeningTo: Book? = null

    private fun accountTime() {
        val start = listeningSince
        val now = SystemClock.elapsedRealtime()
        listeningSince = now
        if (start > 0) listeningTo?.let { Listening.record(this, it, now - start) }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!player.isPlaying) return
            if (SystemClock.elapsedRealtime() - listeningSince >= 15000) accountTime()
            snapshot(persist = SystemClock.elapsedRealtime() - lastSave >= 5000)
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Аудиокниги", NotificationManager.IMPORTANCE_LOW)
        )
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL).setNotificationId(NOTIFICATION_ID).build()
                .apply { setSmallIcon(R.drawable.ic_notification) }
        )
        openPlayer = PendingIntent.getActivity(
            this, NOTIFICATION_ID,
            Intent(this, MainActivity::class.java).setAction("app.abooks.PLAYER")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        player = ExoPlayer.Builder(this, ChapterFactory(this))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(30_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        player.addListener(this)
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openPlayer)
            .setCallback(object : MediaSession.Callback {
                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent,
                ): Boolean {
                    // Media3 1.6 toggles playWhenReady even when another app has silenced us.
                    // Only override that case. Leave cold starts and normal gestures to Media3.
                    if (!player.playWhenReady || player.playbackSuppressionReason !=
                        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    ) return false
                    val key = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                        ?: return false
                    if (key.action != KeyEvent.ACTION_DOWN || key.repeatCount != 0) return false
                    when (key.keyCode) {
                        KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_PLAY -> player.play()
                        else -> return false
                    }
                    return true
                }

                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val saved = Playback.state.value.starting()
                    val book = saved.book
                    val voice = saved.voice
                    if (book == null || voice == null || voice.tracks.isEmpty()) {
                        return Futures.immediateFailedFuture(IllegalStateException("Нет книги для продолжения"))
                    }
                    val items = ChapterSources(applicationContext, book, voice).items()
                    player.setPlaybackSpeed(saved.speed)
                    loaded = voice
                    Playback.publish(saved)
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                        items, saved.chapter, saved.position
                    ))
                }
            }).build()
        addSession(session)
        Playback.service = this
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        if (intent?.action != START) return result
        val now = Playback.state.value
        // A widget can start the process from scratch. Enter foreground before asking for audio
        // focus or opening the network. Media3 replaces this notification using the same ID.
        startForeground(
            NOTIFICATION_ID,
            Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(now.book?.title ?: "ABooks")
                .setContentIntent(openPlayer).setOnlyAlertOnce(true).build(),
        )
        if (now.playing && now.voice != null) {
            resumePlayback()
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    internal fun resumePlayback() {
        val now = Playback.state.value
        val book = now.book ?: return
        val voice = now.voice ?: return
        configuring = true
        try {
            if (loaded !== voice) {
                val items = ChapterSources(applicationContext, book, voice).items()
                loaded = voice
                player.setMediaItems(items, now.chapter, now.position)
            } else if (player.playbackState == Player.STATE_ENDED ||
                player.currentMediaItemIndex != now.chapter || player.currentPosition != now.position
            ) {
                player.seekTo(now.chapter, now.position)
            }
            player.setPlaybackSpeed(now.speed)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        } finally {
            configuring = false
        }
        snapshot()
    }

    internal fun pausePlayback() {
        player.pause()
        snapshot()
    }

    internal fun seek(chapter: Int, position: Long): Boolean {
        if (loaded == null || loaded !== Playback.state.value.voice) return false
        player.seekTo(chapter, position)
        snapshot()
        return true
    }

    internal fun setSpeed(speed: Float) = player.setPlaybackSpeed(speed)

    internal fun clearQueue() {
        snapshot()
        loaded = null
        player.stop()
        player.clearMediaItems()
        stopSelf()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        handler.removeCallbacks(ticker)
        accountTime()
        listeningTo = if (isPlaying) Playback.state.value.book else null
        if (isPlaying) handler.post(ticker)
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) {
            Playback.sleep(0)
            val state = Playback.state.value
            val book = state.book
            val voice = state.voice
            if (book != null && voice != null && loaded === voice &&
                player.currentMediaItemIndex == voice.tracks.lastIndex && player.playerError == null) {
                Listening.finish(this, book)
                Downloads.remove(book.id, voice.voiceId)
            }
        }
        snapshot()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && Playback.state.value.sleepMinutes == -1) {
            Playback.sleep(0)
            player.pause()
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        Playback.publish(Playback.state.value.copy(
            playing = false, loading = false,
            error = when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                    "Не удалось подключиться. Проверьте интернет и нажмите «Слушать»."
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Глава недоступна на сервере. Попробуйте позже."
                else -> "Не удалось воспроизвести главу. Попробуйте ещё раз или выберите другую озвучку."
            },
        ))
    }

    internal fun snapshot(persist: Boolean = true) {
        val now = Playback.state.value
        if (configuring || loaded == null || loaded !== now.voice || player.mediaItemCount == 0) return
        val chapter = player.currentMediaItemIndex
        val duration = player.duration.takeIf { it > 0 } ?: if (chapter == now.chapter) now.duration else 0L
        val ended = player.playbackState == Player.STATE_ENDED
        // ExoPlayer keeps playWhenReady set during transient audio focus loss.
        val playing = player.playWhenReady &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            !ended && player.playerError == null && player.playbackState != Player.STATE_IDLE
        val position = if (ended && duration > 0) duration else player.currentPosition.coerceAtLeast(0)
        if (persist) lastSave = SystemClock.elapsedRealtime()
        Playback.publish(
            now.copy(
                chapter = chapter, position = position, duration = duration,
                playing = playing, loading = playing && player.playbackState == Player.STATE_BUFFERING,
                speed = player.playbackParameters.speed,
            ),
            persist,
        )
    }

    override fun onDestroy() {
        accountTime()
        snapshot()
        handler.removeCallbacks(ticker)
        player.removeListener(this)
        session.release()
        player.release()
        Playback.service = null
        Playback.sleep(0)
        Playback.publish(Playback.state.value.copy(playing = false, loading = false))
        super.onDestroy()
    }
}
