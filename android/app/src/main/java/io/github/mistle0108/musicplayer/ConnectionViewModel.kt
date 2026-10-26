package io.github.mistle0108.musicplayer

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import org.json.JSONObject

class ConnectionViewModel(application: Application) : AndroidViewModel(application) {
    private val libraryStore = LibraryStore(application)
    private val options = application.getSharedPreferences("sync-options", Application.MODE_PRIVATE)
    internal var library by mutableStateOf(try { libraryStore.load() } catch (_: Exception) { MusicLibrary() })
        private set
    internal var catalog by mutableStateOf(library)
        private set
    var wholeLibrary by mutableStateOf(options.getBoolean("all", true))
    var selectedPlaylists by mutableStateOf(options.getStringSet("playlists", emptySet())!!.toSet())
    var progress by mutableStateOf(0f)
        private set
    internal var onSettings: ((MusicLibrary) -> Unit)? = null
    var code by mutableStateOf("")
    var status by mutableStateOf("PC 설정에서 연결 QR을 만들어주세요.")
        private set
    var busy by mutableStateOf(false)
        private set
    private var client: SyncClient? = try { SyncClient(application) } catch (_: Exception) {
        status = "저장된 연결 정보를 읽지 못했습니다. 연결 해제 후 다시 연결해주세요."
        null
    }
    var address by mutableStateOf(client?.connection?.url)
        private set
    private var job: Job? = null
    private var lastCheck = 0L

    private fun work(message: String, operation: suspend () -> String) {
        if (busy) return
        busy = true
        status = message
        job = viewModelScope.launch {
            try {
                status = withContext(Dispatchers.IO) { operation() }
                address = client?.connection?.url
                if (address != null) code = ""
            } catch (error: CancellationException) {
                status = "작업을 취소했습니다. 기존 음악은 그대로 사용할 수 있습니다."
                throw error
            } catch (_: SSLException) {
                status = "PC 인증서를 확인하지 못했습니다. PC의 새 QR로 다시 연결해주세요."
            } catch (_: CertificateException) {
                status = "PC 인증서가 손상됐거나 만료됐습니다. 새 연결 정보를 복사해주세요."
            } catch (error: PairingInputException) {
                status = error.message ?: "PC에서 전체 연결 정보를 다시 복사해주세요."
            } catch (_: SecurityException) {
                status = "PC에 연결하려면 앱 설정에서 로컬 네트워크 접근을 허용해주세요."
            } catch (_: IOException) {
                status = "PC에 연결하지 못했습니다. 같은 네트워크인지, 서버와 방화벽 상태를 확인해주세요."
            } catch (error: IllegalStateException) {
                status = error.message ?: "작업에 실패했습니다. 연결 정보를 확인해주세요."
            } catch (_: Exception) {
                status = "작업에 실패했습니다. 연결 정보와 로컬 네트워크 권한을 확인해주세요."
            } finally { busy = false }
        }
    }

    fun pair() = work("PC에서 연결 요청을 승인해주세요.") {
        val active = client ?: error("연결 해제 후 다시 시도해주세요.")
        active.pair(code.trim())
        "PC 연결을 완료했습니다. ‘지금 동기화’로 음악을 내려받으세요."
    }

    fun download() = work("테스트 파일을 받고 검증하고 있습니다.") {
        (client ?: error("PC를 다시 연결해주세요.")).downloadTest()
    }

    fun readCatalog() = work("PC 라이브러리 정보를 확인하고 있습니다.") {
        val updated = MusicLibrary.parse((client ?: error("PC를 다시 연결해주세요.")).library())
        withContext(Dispatchers.Main) { catalog = updated }
        "PC 음악 ${updated.tracks.size}곡 · 플레이리스트 ${updated.playlists.size}개"
    }

    fun checkForUpdates() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (address == null || busy || now - lastCheck < 60000) return
        lastCheck = now
        work("PC의 변경 사항을 확인하고 있습니다.") {
            val updated = MusicLibrary.parse((client ?: error("PC를 다시 연결해주세요.")).library())
            withContext(Dispatchers.Main) { catalog = updated }
            if (updated.revision != library.revision || updated.serverId != library.serverId) "PC 라이브러리가 변경됐습니다. ‘지금 동기화’를 눌러주세요."
            else "PC 라이브러리와 최신 상태입니다."
        }
    }

    fun sync() {
        val all = wholeLibrary
        val selected = selectedPlaylists.toSet()
        if (!all && selected.isEmpty()) { status = "동기화할 플레이리스트를 선택해주세요."; return }
        options.edit().putBoolean("all", all).putStringSet("playlists", selected).apply()
        work("PC 라이브러리를 확인하고 있습니다.") {
            val active = client ?: error("PC를 다시 연결해주세요.")
            val json = active.library()
            val updated = MusicLibrary.parse(json)
            val wanted = if (all) updated.tracks.map { it.id }.toSet() else updated.playlists.filter { it.id in selected }.flatMap { it.trackIds }.toSet()
            check(all || updated.playlists.any { it.id in selected }) { "선택한 플레이리스트가 PC에 없습니다. 목록을 다시 확인해주세요." }
            val pending = updated.tracks.filter { it.id in wanted && !libraryStore.ready(it) }.distinctBy { it.hash }
            val total = pending.sumOf { it.size }.coerceAtLeast(1)
            val available = android.os.StatFs(getApplication<Application>().filesDir.path).availableBytes
            check(available > pending.sumOf { it.size } + 16L * 1024 * 1024) { "폰의 저장 공간이 부족합니다." }
            var done = 0L
            var lastPercent = -1
            withContext(Dispatchers.Main) { progress = 0f; catalog = updated }
            for ((index, track) in pending.withIndex()) {
                withContext(Dispatchers.Main) { status = "음악 ${index + 1}/${pending.size} · ${track.title}" }
                active.downloadMusic(track, updated.revision, libraryStore) { received ->
                    val percent = ((done + received) * 100 / total).toInt()
                    if (percent != lastPercent) { lastPercent = percent; withContext(Dispatchers.Main) { progress = percent / 100f } }
                }
                done += track.size
                withContext(Dispatchers.Main) { progress = (done.toFloat() / total).coerceIn(0f, 1f) }
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            json.put("syncedAt", System.currentTimeMillis())
            libraryStore.save(json)
            val saved = MusicLibrary.parse(json)
            withContext(Dispatchers.Main) {
                if (library.serverId != saved.serverId || library.shuffle != saved.shuffle || library.repeat != saved.repeat) onSettings?.invoke(saved)
                library = saved; catalog = saved; progress = 1f
            }
            "동기화 완료 · ${saved.tracks.count(libraryStore::ready)}곡 저장 · 새 다운로드 ${pending.size}곡"
        }
    }

    internal fun ready(track: MusicTrack) = libraryStore.ready(track)

    fun cancel() { job?.cancel(); viewModelScope.launch(Dispatchers.IO) { client?.cancelNetworking() } }
    fun scanFailed() { status = "QR을 읽지 못했습니다. 다시 스캔하거나 수동 연결 정보를 붙여넣어주세요." }
    fun scanned(value: String) {
        try {
            parsePairingInvitation(value)
            code = value
            status = "QR을 읽었습니다. ‘PC에 연결’을 누른 뒤 PC에서 승인해주세요."
        } catch (error: PairingInputException) { status = error.message ?: "PC의 연결 QR을 다시 스캔해주세요." }
    }
    fun validateInput(): Boolean = try {
        parsePairingInvitation(code)
        true
    } catch (error: PairingInputException) {
        status = error.message ?: "PC에서 전체 연결 정보를 다시 복사해주세요."
        false
    }
    fun permissionDenied() { status = "PC에 연결하려면 로컬 네트워크 접근을 허용해주세요." }

    fun forget() {
        if (busy) return
        try {
            ConnectionStore(getApplication()).clear()
            client = SyncClient(getApplication())
            address = null
            code = ""
            status = "폰의 연결 정보를 지웠습니다. PC에서도 등록 기기를 해제할 수 있습니다."
        } catch (_: Exception) { status = "연결 정보를 지우지 못했습니다. 앱을 다시 열어주세요." }
    }
}
