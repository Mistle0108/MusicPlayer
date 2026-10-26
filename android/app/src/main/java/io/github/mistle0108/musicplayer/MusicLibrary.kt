package io.github.mistle0108.musicplayer

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

internal data class MusicTrack(val id: String, val title: String, val artist: String, val album: String,
    val duration: Double, val size: Long, val hash: String, val artwork: String?)
internal data class MusicPlaylist(val id: String, val name: String, val trackIds: List<String>)
internal data class MusicLibrary(val serverId: String = "", val revision: String = "", val tracks: List<MusicTrack> = emptyList(),
    val playlists: List<MusicPlaylist> = emptyList(), val favorites: Set<String> = emptySet(), val syncedAt: Long = 0,
    val shuffle: Boolean = false, val repeat: String = "off") {
    companion object {
        fun parse(json: JSONObject): MusicLibrary {
            val tracks = json.getJSONArray("tracks")
            val playlists = json.getJSONArray("playlists")
            val favorites = json.getJSONArray("favorites")
            return MusicLibrary(json.getString("serverId"), json.getString("revision"), (0 until tracks.length()).map {
                val t = tracks.getJSONObject(it)
                val id = t.getString("id"); val hash = t.getString("sha256")
                check(id.matches(Regex("[a-zA-Z0-9_-]{1,100}")) && hash.matches(Regex("[a-f0-9]{64}"))) { "잘못된 음악 정보입니다." }
                MusicTrack(id, t.getString("title"), t.getString("artist"), t.optString("album"), t.optDouble("duration", 0.0),
                    t.getLong("size").also { size -> check(size >= 0) }, hash, t.optString("artwork").takeIf { a -> a.startsWith("data:image/") })
            }, (0 until playlists.length()).map {
                val p = playlists.getJSONObject(it); val ids = p.getJSONArray("trackIds")
                MusicPlaylist(p.getString("id"), p.getString("name"), (0 until ids.length()).map(ids::getString))
            }, (0 until favorites.length()).map(favorites::getString).toSet(), json.optLong("syncedAt"),
                json.optJSONObject("playback")?.optBoolean("shuffle") ?: false, json.optJSONObject("playback")?.optString("repeat") ?: "off")
        }
    }
}

internal class LibraryStore(private val context: Context, private val name: String = "library") {
    private val file get() = AtomicFile(File(context.filesDir, "$name.json"))
    fun load(): MusicLibrary = try { MusicLibrary.parse(JSONObject(file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })) }
        catch (_: java.io.FileNotFoundException) { MusicLibrary() }
    fun save(json: JSONObject) {
        val output = file.startWrite()
        try { output.write(json.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw error }
    }
    fun musicFile(track: MusicTrack) = File(context.filesDir, "music/${track.hash}")
    fun ready(track: MusicTrack) = musicFile(track).let { it.isFile && it.length() == track.size }
}
