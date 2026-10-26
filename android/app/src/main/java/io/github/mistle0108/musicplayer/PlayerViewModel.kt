package io.github.mistle0108.musicplayer

import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PlayerViewModel(application: Application) : AndroidViewModel(application) {
    internal var controller: MediaController? = null
        private set
    var currentId by mutableStateOf<String?>(null); private set
    var title by mutableStateOf(""); private set
    var artist by mutableStateOf(""); private set
    var playing by mutableStateOf(false); private set
    var shuffle by mutableStateOf(false); private set
    var repeat by mutableStateOf(Player.REPEAT_MODE_OFF); private set
    var position by mutableStateOf(0L); private set
    var duration by mutableStateOf(0L); private set
    var queue by mutableStateOf<List<String>>(emptyList()); private set
    var queueIndex by mutableStateOf(0); private set
    var error by mutableStateOf<String?>(null); private set
    private val future = MediaController.Builder(application, SessionToken(application, ComponentName(application, PlaybackService::class.java))).buildAsync()
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
        override fun onPlayerError(error: PlaybackException) { this@PlayerViewModel.error = "이 음악을 재생하지 못했습니다. 파일 형식과 다운로드 상태를 확인해주세요." }
    }
    init {
        future.addListener({
            try { controller = future.get(); controller?.addListener(listener); refresh() }
            catch (_: Exception) { error = "재생 서비스를 시작하지 못했습니다. 앱을 다시 열어주세요." }
        }, ContextCompat.getMainExecutor(application))
        viewModelScope.launch { while (true) { delay(500); refreshPosition() } }
    }
    private fun refreshPosition() { controller?.let { position = it.currentPosition.coerceAtLeast(0); duration = if (it.duration == C.TIME_UNSET) 0 else it.duration.coerceAtLeast(0) } }
    private fun refresh() {
        controller?.let {
            currentId = it.currentMediaItem?.mediaId; title = it.mediaMetadata.title?.toString() ?: ""; artist = it.mediaMetadata.artist?.toString() ?: ""
            playing = it.isPlaying; shuffle = it.shuffleModeEnabled; repeat = it.repeatMode
            queue = (0 until it.mediaItemCount).map { i -> it.getMediaItemAt(i).mediaId }; queueIndex = it.currentMediaItemIndex
        }; refreshPosition()
    }
    internal fun play(tracks: List<MusicTrack>, index: Int = 0) {
        if (tracks.isEmpty()) return
        error = null
        controller?.let { it.setMediaItems(tracks.map { t -> MediaItem.Builder().setMediaId(t.id).build() }, index.coerceIn(tracks.indices), 0); it.prepare(); it.play() }
    }
    internal fun next(track: MusicTrack) { controller?.let { it.addMediaItem(it.currentMediaItemIndex.coerceAtLeast(0) + if (it.mediaItemCount > 0) 1 else 0, MediaItem.Builder().setMediaId(track.id).build()) } }
    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else { it.prepare(); it.play() } } }
    fun previous() { controller?.sendCustomCommand(SessionCommand(PlaybackService.PREVIOUS, Bundle.EMPTY), Bundle.EMPTY) }
    fun next() { controller?.sendCustomCommand(SessionCommand(PlaybackService.NEXT, Bundle.EMPTY), Bundle.EMPTY) }
    fun seek(value: Long) {
        controller?.let {
            position = value.coerceIn(0L, duration)
            it.seekTo(position)
        }
    }
    fun jump(index: Int) { controller?.let { it.seekToDefaultPosition(index); it.prepare(); it.play() } }
    fun toggleShuffle() { controller?.sendCustomCommand(SessionCommand(PlaybackService.SHUFFLE, Bundle.EMPTY), Bundle.EMPTY) }
    fun toggleRepeat() { controller?.sendCustomCommand(SessionCommand(PlaybackService.REPEAT, Bundle.EMPTY), Bundle.EMPTY) }
    internal fun applySettings(library: MusicLibrary) { controller?.let { it.shuffleModeEnabled = library.shuffle; it.repeatMode = when (library.repeat) { "all" -> Player.REPEAT_MODE_ALL; "one" -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF } } }
    override fun onCleared() { controller?.removeListener(listener); MediaController.releaseFuture(future); super.onCleared() }
}
