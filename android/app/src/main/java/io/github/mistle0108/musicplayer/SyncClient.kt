package io.github.mistle0108.musicplayer

import android.content.Context
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.coroutineContext

internal data class PcConnection(val url: String, val fingerprint: String, val certificate: String, val serverId: String, val token: String) {
    fun json() = JSONObject().put("url", url).put("fingerprint", fingerprint).put("certificate", certificate).put("serverId", serverId).put("token", token)
}

internal class SyncClient(private val context: Context, storageName: String = "pc-connection") {
    @Volatile private var activeRequest: HttpsURLConnection? = null
    private val store = ConnectionStore(context, storageName)
    var connection: PcConnection? = store.load()?.let {
        PcConnection(it.getString("url"), it.getString("fingerprint"), it.getString("certificate"), it.getString("serverId"), it.getString("token"))
    }
        private set

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun open(pc: PcConnection, route: String, token: String? = pc.token): HttpsURLConnection {
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(
            Base64.decode(pc.certificate, Base64.NO_WRAP).inputStream()) as X509Certificate
        if (!MessageDigest.isEqual(sha256(certificate.encoded).hex().toByteArray(Charsets.US_ASCII),
                pc.fingerprint.toByteArray(Charsets.US_ASCII))) throw SSLPeerUnverifiedException("PC identity mismatch")
        certificate.checkValidity()
        val anchors = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("paired-pc", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(anchors) }
        val tls = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        return (URI(pc.url + route).toURL().openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = tls.socketFactory
            // Keep the platform's hostname/IP SAN verification. Only this PC's pinned certificate is trusted.
            instanceFollowRedirects = false
            connectTimeout = 6000
            readTimeout = 8000
            useCaches = false
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
        }.also { activeRequest = it }
    }

    private fun json(pc: PcConnection, route: String, token: String? = pc.token, body: JSONObject? = null, limit: Int = 65536): JSONObject {
        val request = open(pc, route, token)
        if (route == "/api/v1/library") request.readTimeout = 120000
        try {
            if (body != null) {
                request.requestMethod = "POST"
                request.doOutput = true
                request.setRequestProperty("Content-Type", "application/json")
                request.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            when (request.responseCode) {
                200, 202 -> Unit
                401 -> error("PC 연결 권한이 없습니다. PC에서 연결 상태를 확인하고 다시 연결해주세요.")
                403 -> error("연결 정보가 만료되었거나 거절되었습니다. 새 QR을 만들어주세요.")
                409 -> error(if (route == "/api/v1/library") "PC가 라이브러리를 준비 중입니다. 잠시 후 다시 동기화해주세요." else "PC에서 기존 연결 요청을 먼저 처리해주세요.")
                429 -> error("요청이 많습니다. 잠시 후 다시 시도해주세요.")
                else -> error("PC 요청에 실패했습니다. 다시 시도해주세요.")
            }
            val bytes = request.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= limit) { "PC 응답이 너무 큽니다." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return JSONObject(String(bytes, Charsets.UTF_8))
        } finally { request.disconnect() }
    }

    suspend fun pair(payload: String) {
        val invitation = parsePairingInvitation(payload)
        val pc = invitation.pc
        val pending = json(pc, "/api/v1/pair", null, JSONObject().put("invite", invitation.invite).put("name", Build.MODEL.take(80)))
        val id = pending.getString("id")
        val poll = pending.getString("pollSecret")
        check(id.matches(Regex("[a-f0-9-]{36}")) && poll.matches(Regex("[A-Za-z0-9_-]{43}")))
        repeat(60) {
            coroutineContext.ensureActive()
            val status = json(pc, "/api/v1/pair/$id", poll)
            when (status.getString("status")) {
                "approved" -> {
                    check(status.getString("serverId") == pc.serverId) { "PC 정보가 일치하지 않습니다." }
                    val token = status.getString("token")
                    check(token.matches(Regex("[A-Za-z0-9_-]{43}")))
                    val connected = pc.copy(token = token)
                    store.save(connected.json())
                    connection = connected
                    return
                }
                "denied" -> error("PC에서 연결을 거절했습니다.")
                "pending" -> delay(2000)
                else -> error("잘못된 연결 상태입니다.")
            }
        }
        error("승인 대기 시간이 지났습니다. 새 QR로 다시 연결해주세요.")
    }

    suspend fun downloadTest(): String {
        val pc = connection ?: error("PC를 먼저 연결해주세요.")
        val status = json(pc, "/api/v1/status")
        check(status.getInt("version") == 1 && status.getString("serverId") == pc.serverId) { "PC 정보가 바뀌었습니다. 다시 연결해주세요." }
        val test = status.getJSONObject("test")
        val size = test.getLong("size")
        val expectedHash = test.getString("sha256")
        check(size in 1..1048576 && expectedHash.matches(Regex("[a-f0-9]{64}"))) { "잘못된 테스트 파일 정보입니다." }
        val partial = File(context.filesDir, "connection-test.bin.part")
        val request = open(pc, "/api/v1/test-file")
        try {
            check(request.responseCode == 200) { "파일을 받지 못했습니다. PC에서 연결 상태를 확인해주세요." }
            check(request.contentLengthLong == size) { "파일 크기가 일치하지 않습니다." }
            val hash = MessageDigest.getInstance("SHA-256")
            var received = 0L
            request.inputStream.use { input -> partial.outputStream().use { output ->
                val buffer = ByteArray(16384)
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    received += count
                    check(received <= size) { "예상보다 큰 파일입니다." }
                    output.write(buffer, 0, count)
                    hash.update(buffer, 0, count)
                }
            } }
            check(received == size && hash.digest().hex() == expectedHash) { "파일 검증에 실패했습니다. 다시 시도해주세요." }
            Files.move(partial.toPath(), File(context.filesDir, "connection-test.bin").toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return "다운로드 완료 · $received 바이트 · SHA-256 일치"
        } finally { request.disconnect(); partial.delete() }
    }

    fun disconnect() { store.clear(); connection = null }
    fun cancelNetworking() { activeRequest?.disconnect() }

    suspend fun library(): JSONObject {
        val pc = connection ?: error("PC를 먼저 연결해주세요.")
        val result = json(pc, "/api/v1/library", limit = 32 * 1024 * 1024)
        check(result.getInt("version") == 1 && result.getString("serverId") == pc.serverId) { "PC 정보가 바뀌었습니다. 다시 연결해주세요." }
        return result
    }

    suspend fun downloadMusic(track: MusicTrack, revision: String, store: LibraryStore, progress: suspend (Long) -> Unit) {
        val pc = connection ?: error("PC를 먼저 연결해주세요.")
        val target = store.musicFile(track)
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs()) { "음악 저장 폴더를 만들지 못했습니다." }
        val partial = File(target.path + ".part")
        val offset = partial.length().takeIf { it in 1 until track.size } ?: 0L
        val request = open(pc, "/api/v1/files/${track.id}?revision=$revision")
        if (offset > 0) request.setRequestProperty("Range", "bytes=$offset-")
        try {
            check(request.responseCode == if (offset > 0) 206 else 200) { "음악을 받지 못했습니다. PC에서 파일이 바뀌었다면 다시 동기화해주세요." }
            check(request.contentLengthLong == track.size - offset) { "파일 크기가 일치하지 않습니다." }
            val hash = MessageDigest.getInstance("SHA-256")
            if (offset > 0) partial.inputStream().use { previous ->
                val buffer = ByteArray(65536)
                while (true) { coroutineContext.ensureActive(); val count = previous.read(buffer); if (count < 0) break; hash.update(buffer, 0, count) }
            }
            var received = offset
            request.inputStream.use { input -> java.io.FileOutputStream(partial, offset > 0).use { output ->
                val buffer = ByteArray(65536)
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    received += count
                    check(received <= track.size) { "예상보다 큰 음악 파일입니다." }
                    output.write(buffer, 0, count); hash.update(buffer, 0, count); progress(received)
                }
            } }
            if (received != track.size || hash.digest().hex() != track.hash) {
                partial.delete()
                error("음악 파일 검증에 실패했습니다. 다시 동기화해주세요.")
            }
            coroutineContext.ensureActive()
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { request.disconnect() }
    }
}
