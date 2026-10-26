package io.github.mistle0108.musicplayer

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionError
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private var publishedModes: Pair<Boolean, Int>? = null
    private val handler = Handler(Looper.getMainLooper())
    private val checkpoint = object : Runnable {
        override fun run() { save(); handler.postDelayed(this, 5000) }
    }

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
        }
        session = MediaSession.Builder(this, player).setCallback(object : MediaSession.Callback {
            override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                if (controller.uid != android.os.Process.myUid() && !controller.isTrusted) return MediaSession.ConnectionResult.reject()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                    .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SessionCommand(SHUFFLE, Bundle.EMPTY)).add(SessionCommand(REPEAT, Bundle.EMPTY))
                        .add(SessionCommand(PREVIOUS, Bundle.EMPTY)).add(SessionCommand(NEXT, Bundle.EMPTY)).build()).build()
            }
            override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, items: List<MediaItem>): ListenableFuture<List<MediaItem>> {
                // Resolve IDs ourselves; controllers cannot make the service play a network URL or an arbitrary private file.
                val store = LibraryStore(this@PlaybackService)
                val tracks = store.load().tracks.associateBy { it.id }
                return Futures.immediateFuture(items.mapNotNull { item -> tracks[item.mediaId]?.takeIf(store::ready)?.let { mediaItem(it, store) } })
            }
            override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                when (command.customAction) {
                    SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                    REPEAT -> player.repeatMode = nextRepeat(player.repeatMode)
                    PREVIOUS -> skip(forward = false)
                    NEXT -> skip(forward = true)
                    else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
        }).setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setSessionExtras(Bundle().apply {
                putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
                putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
            }).build()
        restore()
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { buttons(); save() }
        })
        buttons()
        handler.postDelayed(checkpoint, 5000)
    }

    private fun skip(forward: Boolean) {
        if (player.mediaItemCount == 0) return
        val timeline = player.currentTimeline
        val current = player.currentMediaItemIndex.coerceAtLeast(0)
        // Manual navigation wraps like the PC player, independently of automatic repeat.
        // Timeline navigation preserves the current shuffle order without changing repeat mode.
        val target = if (forward) timeline.getNextWindowIndex(current, Player.REPEAT_MODE_ALL, player.shuffleModeEnabled)
            else timeline.getPreviousWindowIndex(current, Player.REPEAT_MODE_ALL, player.shuffleModeEnabled)
        if (target == C.INDEX_UNSET) return
        player.seekToDefaultPosition(target)
        player.prepare()
        player.play()
    }

    private fun buttons() {
        val shuffle = player.shuffleModeEnabled
        val repeat = player.repeatMode
        val modes = shuffle to repeat
        if (modes == publishedModes) return
        publishedModes = modes
        session?.setMediaButtonPreferences(listOf(
            // Keep navigation slots populated even at queue boundaries. Otherwise System UI can
            // move a mode button into the missing next/previous slot when repeat/shuffle changes.
            CommandButton.Builder(CommandButton.ICON_PREVIOUS).setDisplayName("이전 곡")
                .setSessionCommand(SessionCommand(PREVIOUS, Bundle.EMPTY)).setSlots(CommandButton.SLOT_BACK).build(),
            CommandButton.Builder(CommandButton.ICON_NEXT).setDisplayName("다음 곡")
                .setSessionCommand(SessionCommand(NEXT, Bundle.EMPTY)).setSlots(CommandButton.SLOT_FORWARD).build(),
            CommandButton.Builder(if (shuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF)
                .setDisplayName(if (shuffle) "셔플 켜짐" else "셔플 꺼짐").setSessionCommand(SessionCommand(SHUFFLE, Bundle.EMPTY))
                .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW).build(),
            CommandButton.Builder(when (repeat) { Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE; Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL; else -> CommandButton.ICON_REPEAT_OFF })
                .setDisplayName(when (repeat) { Player.REPEAT_MODE_ONE -> "한 곡 반복"; Player.REPEAT_MODE_ALL -> "전체 반복"; else -> "반복 꺼짐" })
                .setSessionCommand(SessionCommand(REPEAT, Bundle.EMPTY)).setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW).build()
        ))
    }

    private fun save() {
        val queue = JSONArray()
        for (i in 0 until player.mediaItemCount) queue.put(player.getMediaItemAt(i).mediaId)
        getSharedPreferences("playback", MODE_PRIVATE).edit().putString("queue", queue.toString())
            .putInt("index", player.currentMediaItemIndex.coerceAtLeast(0)).putLong("position", player.currentPosition.coerceAtLeast(0))
            .putBoolean("shuffle", player.shuffleModeEnabled).putInt("repeat", player.repeatMode).apply()
    }

    private fun restore() {
        try {
            val prefs = getSharedPreferences("playback", MODE_PRIVATE)
            val store = LibraryStore(this)
            val library = store.load()
            val tracks = library.tracks.associateBy { it.id }
            val ids = JSONArray(prefs.getString("queue", "[]"))
            val oldIndex = prefs.getInt("index", 0)
            var start = 0
            val items = (0 until ids.length()).mapNotNull { i ->
                tracks[ids.getString(i)]?.takeIf(store::ready)?.let { if (i < oldIndex) start++; mediaItem(it, store) }
            }
            if (items.isNotEmpty()) player.setMediaItems(items, start.coerceAtMost(items.lastIndex), prefs.getLong("position", 0))
            player.shuffleModeEnabled = prefs.getBoolean("shuffle", library.shuffle)
            player.repeatMode = prefs.getInt("repeat", when (library.repeat) { "all" -> Player.REPEAT_MODE_ALL; "one" -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF })
        } catch (_: Exception) { /* An unusable saved queue must not prevent opening the player. */ }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        handler.removeCallbacks(checkpoint)
        save()
        session?.release(); session = null
        player.release()
        super.onDestroy()
    }

    companion object {
        const val SHUFFLE = "music.shuffle"
        const val REPEAT = "music.repeat"
        const val PREVIOUS = "music.previous"
        const val NEXT = "music.next"
        fun nextRepeat(mode: Int) = when (mode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }
        internal fun mediaItem(track: MusicTrack, store: LibraryStore): MediaItem = MediaItem.Builder().setMediaId(track.id)
            .setUri(Uri.fromFile(store.musicFile(track))).setMediaMetadata(MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist)
                .setAlbumTitle(track.album).apply {
                    track.artwork?.substringAfter("base64,", "")?.takeIf { it.isNotBlank() }?.let {
                        try { setArtworkData(android.util.Base64.decode(it, android.util.Base64.DEFAULT), MediaMetadata.PICTURE_TYPE_FRONT_COVER) } catch (_: IllegalArgumentException) { }
                    }
                }.build()).build()
    }
}
