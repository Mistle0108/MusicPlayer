package io.github.mistle0108.musicplayer

import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException

internal class PairingInputException(message: String) : Exception(message)
internal data class PairingInvitation(val pc: PcConnection, val invite: String)

internal fun parsePairingInvitation(payload: String): PairingInvitation {
    fun invalid(message: String): Nothing = throw PairingInputException(message)
    val text = payload.trim().removePrefix("\uFEFF").trim()
    if (text.isEmpty()) invalid("PC에서 QR을 스캔하거나 ‘수동 연결 정보 복사’로 복사한 전체 내용을 붙여넣어주세요.")
    if (text.startsWith("http", ignoreCase = true) || text.matches(Regex("[0-9.:/]+"))) {
        invalid("PC 주소만으로는 연결할 수 없습니다. PC의 ‘수동 연결 정보 복사’를 눌러 전체 내용을 붙여넣어주세요.")
    }
    if (text.length > 4096) invalid("연결 정보가 너무 깁니다. PC에서 새 연결 정보를 복사해주세요.")
    val data = try { JSONObject(text) } catch (_: JSONException) {
        invalid("연결 정보 형식이 올바르지 않습니다. PC의 ‘수동 연결 정보 복사’로 전체 내용을 다시 복사해주세요.")
    }
    if (data.optString("type") != "music-player-pair" || data.optInt("version") != 1) {
        invalid("Music Player 연결용 QR 또는 연결 정보가 아닙니다. PC 앱에서 새 QR을 만들어주세요.")
    }
    val url = try { URI(data.optString("url")) } catch (_: URISyntaxException) { invalid("연결 정보의 PC 주소가 올바르지 않습니다. 새 QR로 다시 연결해주세요.") }
    val host = url.host ?: invalid("연결 정보에 PC 주소가 없습니다. 전체 내용을 다시 복사해주세요.")
    val parts = host.split('.')
    val octets = parts.mapNotNull { it.toIntOrNull() }
    if (parts.size != 4 || octets.size != 4 || octets.any { it !in 0..255 } ||
        !(octets[0] == 10 || octets[0] == 192 && octets[1] == 168 || octets[0] == 172 && octets[1] in 16..31) ||
        url.scheme != "https" || url.port !in 1..65535 || url.userInfo != null || url.rawQuery != null ||
        url.rawFragment != null || !url.rawPath.isNullOrEmpty()) {
        invalid("로컬 PC의 HTTPS 연결 정보만 사용할 수 있습니다. PC에서 새 QR을 만들어주세요.")
    }
    val fingerprint = data.optString("fingerprint")
    val serverId = data.optString("serverId")
    val invite = data.optString("invite")
    val certificate = data.optString("certificate")
    if (!fingerprint.matches(Regex("[a-f0-9]{64}")) || !serverId.matches(Regex("[a-f0-9-]{36}")) ||
        !invite.matches(Regex("[A-Za-z0-9_-]{43}")) || certificate.isEmpty() || certificate.length > 8192) {
        invalid("연결 정보가 일부 빠졌거나 손상됐습니다. PC의 ‘수동 연결 정보 복사’로 전체 내용을 다시 복사해주세요.")
    }
    return PairingInvitation(PcConnection(url.toString(), fingerprint, certificate, serverId, ""), invite)
}
