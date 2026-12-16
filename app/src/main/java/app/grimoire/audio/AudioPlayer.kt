package app.grimoire.audio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.grimoire.GrimoireApp
import app.grimoire.MainActivity
import app.grimoire.data.AudioChapter
import app.grimoire.data.AudioInfo
import app.grimoire.data.Ops
import app.grimoire.data.seriesKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the player shows: the book, where it is, and the sleep timer. */
data class PlayerState(
    val id: String? = null,
    val playing: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val speed: Float = 1f,
    /** Time the sleep timer stops playback at (ms since epoch), or -1 for "end of chapter". */
    val sleepAt: Long? = null,
    val error: String? = null,
)

/**
 * The one audiobook player of the app (ExoPlayer), kept while the screens come and go; the
 * [PlaybackService] puts it in the notification and on the lock screen. The position is saved in
 * the synced progress as it plays (in memory every few seconds, on disk every minute and on pause).
 */
class AudioPlayer(private val app: GrimoireApp) {
    private val _state = MutableStateFlow(PlayerState(speed = app.audio.speed))
    val state: StateFlow<PlayerState> = _state

    private var ticker: Job? = null
    private var lastSaved = 0L
    private var lastWritten = 0L

    val player: ExoPlayer by lazy {
        ExoPlayer.Builder(app)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(BACK_MS)
            .setSeekForwardIncrementMs(FORWARD_MS)
            .build().apply {
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        refresh()
                        if (!isPlaying) save(persist = true)
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) knowDuration()
                        if (playbackState == Player.STATE_ENDED) finished()
                        refresh()
                    }

                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        _state.value = _state.value.copy(error = "Lecture impossible : ${error.errorCodeName}")
                    }
                })
            }
    }

    private val chapters: List<AudioChapter> get() = _state.value.id?.let { app.audio.item(it)?.audio?.chapters }.orEmpty()

    /** Plays the book [id] from its file at [uri], where it was left (or from [start]). */
    fun play(id: String, uri: Uri, start: Long? = null) {
        val item = app.audio.item(id)
        val key = seriesKey(AudioBooks.SOURCE, id)
        val progress = app.store.data.value.progress[key]
        val finished = AudioBooks.READ in progress?.read.orEmpty()
        val from = start ?: if (finished) 0L else (progress?.last?.page ?: 0) * 1000L
        if (_state.value.id == id && player.mediaItemCount > 0) {
            if (start != null) player.seekTo(start)
            player.play()
            return
        }
        save(persist = true)
        if (finished && start == null) app.store.update(op = Ops.markUnread(key, listOf(AudioBooks.READ)))
        val meta = MediaMetadata.Builder()
            .setTitle(item?.title)
            .setArtist(item?.audio?.authors?.joinToString(", "))
            .setArtworkUri((item?.cover ?: app.audio.localCover(id))?.let(Uri::parse))
            .build()
        app.startService(Intent(app, PlaybackService::class.java))
        player.setMediaItem(MediaItem.Builder().setUri(uri).setMediaId(id).setMediaMetadata(meta).build(), from)
        player.setPlaybackParameters(PlaybackParameters(app.audio.speed))
        player.prepare()
        player.play()
        _state.value = PlayerState(id = id, position = from, duration = item?.audio?.duration ?: 0, speed = app.audio.speed)
        startTicker()
    }

    fun toggle() = if (player.isPlaying) player.pause() else {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }

    fun pause() = player.pause()

    fun seekTo(ms: Long) {
        player.seekTo(ms.coerceIn(0, duration().coerceAtLeast(0)))
        refresh()
        save(persist = false)
    }

    fun back() = seekTo(player.currentPosition - BACK_MS)

    fun forward() = seekTo(player.currentPosition + FORWARD_MS)

    fun chapter(index: Int) {
        chapters.getOrNull(index)?.let { seekTo(it.start) }
    }

    /** The previous chapter, or the start of this one when a few seconds in. */
    fun previousChapter() {
        val i = AudioBooks.chapterAt(chapters, player.currentPosition)
        val start = chapters.getOrNull(i)?.start ?: 0
        if (player.currentPosition - start > 4_000) seekTo(start) else chapter(i - 1)
    }

    fun nextChapter() = chapter(AudioBooks.chapterAt(chapters, player.currentPosition) + 1)

    fun setSpeed(speed: Float) {
        app.audio.speed = speed
        player.setPlaybackParameters(PlaybackParameters(speed))
        _state.value = _state.value.copy(speed = speed)
    }

    /** Stops in [minutes], at the end of the chapter (-1), or never (null). */
    fun sleep(minutes: Int?) {
        _state.value = _state.value.copy(
            sleepAt = when (minutes) {
                null -> null
                -1 -> -1
                else -> System.currentTimeMillis() + minutes * 60_000L
            },
        )
    }

    /** Stops and forgets the book (its position is saved). */
    fun stop() {
        save(persist = true)
        player.stop()
        player.clearMediaItems()
        ticker?.cancel()
        _state.value = PlayerState(speed = app.audio.speed)
    }

    private fun duration(): Long = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: _state.value.duration

    private fun refresh() {
        _state.value = _state.value.copy(playing = player.isPlaying, position = player.currentPosition.coerceAtLeast(0), duration = duration())
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = app.scope.launch {
            while (isActive) {
                delay(500)
                if (_state.value.id == null) continue
                val before = _state.value.position
                refresh()
                val s = _state.value
                if (s.playing) {
                    when {
                        s.sleepAt == -1L -> {
                            val next = chapters.getOrNull(AudioBooks.chapterAt(chapters, before) + 1)?.start
                            if (next != null && before < next && s.position >= next - 400) {
                                player.pause()
                                sleep(null)
                            }
                        }
                        s.sleepAt != null && System.currentTimeMillis() >= s.sleepAt -> {
                            player.pause()
                            sleep(null)
                        }
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastSaved > 10_000) save(persist = now - lastWritten > 60_000)
                }
            }
        }
    }

    /** The position goes to the synced progress: in memory, and to the file when [persist]. */
    fun save(persist: Boolean) {
        val id = _state.value.id ?: return
        if (player.mediaItemCount == 0) return
        val position = player.currentPosition.coerceAtLeast(0)
        val duration = duration()
        val index = AudioBooks.chapterAt(chapters, position)
        val title = chapters.getOrNull(index)?.title?.ifBlank { null } ?: "Chapitre ${index + 1}"
        val now = System.currentTimeMillis()
        lastSaved = now
        if (persist) lastWritten = now
        app.store.update(persist = persist, op = Ops.audioPosition(seriesKey(AudioBooks.SOURCE, id), index, title, (position / 1000).toInt(), (duration / 1000).toInt()))
    }

    /** The real length, once the player knows it, goes to the library (every device shows it). */
    private fun knowDuration() {
        val id = _state.value.id ?: return
        val item = app.audio.item(id) ?: return
        val d = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val audio = item.audio ?: AudioInfo()
        if (kotlin.math.abs(audio.duration - d) > 2_000) {
            app.store.update(op = Ops.addAudiobook(item.copy(cover = null, audio = audio.copy(duration = d))))
        }
    }

    private fun finished() {
        val id = _state.value.id ?: return
        save(persist = false)
        app.store.update(op = Ops.markRead(seriesKey(AudioBooks.SOURCE, id), listOf(AudioBooks.READ)))
    }

    companion object {
        const val BACK_MS = 10_000L
        const val FORWARD_MS = 30_000L
        val SPEEDS = listOf(0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f)
    }
}

/** Keeps the player going in the background, with the media notification and lock screen controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as GrimoireApp
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, app.player.player).setSessionActivity(open).build().also { addSession(it) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        (application as GrimoireApp).player.save(persist = true)
        session?.release()
        session = null
        super.onDestroy()
    }
}
