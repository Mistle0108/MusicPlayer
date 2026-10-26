package io.github.mistle0108.musicplayer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import javax.net.ssl.SSLException
import android.util.Base64
import java.security.MessageDigest
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.Matrix
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.BinaryBitmap
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.json.JSONObject
import org.junit.Assert.assertEquals
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.media.session.MediaController as PlatformController
import android.media.session.MediaSession as PlatformSession
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ConnectionTest {
    @Test
    fun invalidManualInputExplainsWhatToCopy() {
        for ((input, message) in listOf("https://192.168.0.7:40443" to "주소만", "192.168.0.7:40443" to "주소만",
            "not-json" to "형식", "{\"type\":\"music-player-pair\",\"version\":1,\"url\":\"https://192.168.0.7:40443\"}" to "일부")) {
            try { parsePairingInvitation(input); fail("Invalid manual input must be rejected") }
            catch (error: PairingInputException) { assertTrue(error.message!!.contains(message)) }
        }
        val valid = JSONObject().put("type", "music-player-pair").put("version", 1).put("url", "https://192.168.0.7:40443")
            .put("fingerprint", "a".repeat(64)).put("serverId", "12345678-1234-1234-1234-123456789012")
            .put("certificate", "test-certificate").put("invite", "a".repeat(43))
        assertEquals("https://192.168.0.7:40443", parsePairingInvitation(" \uFEFF" + valid.toString(2) + "\n").pc.url)
        for (address in listOf("http://192.168.0.7:40443", "https://example.com:40443", "https://192.168.0.7:40443/file")) {
            try { parsePairingInvitation(JSONObject(valid.toString()).put("url", address).toString()); fail("Unsafe address accepted") }
            catch (_: PairingInputException) { }
        }
    }

    @Test
    fun displayedQrCanBeDecodedAtItsActualSize() {
        val args = InstrumentationRegistry.getArguments()
        val png = args.getString("qrPng")
        val invitation = args.getString("pairing")
        assumeTrue(!png.isNullOrBlank() && !invitation.isNullOrBlank())
        val bytes = Base64.decode(png, Base64.NO_WRAP)
        val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull(original)
        try {
            // Decode the actual desktop display and a rotated view without replacing real camera verification.
            for (rotation in listOf(0f, 90f)) {
                val bitmap = if (rotation == 0f) original else Bitmap.createBitmap(original, 0, 0,
                    original.width, original.height, Matrix().apply { postRotate(rotation) }, false)
                val width = bitmap.width
                val height = bitmap.height
                assertTrue("Desktop capture must remain square", kotlin.math.abs(width - height) <= 1)
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                val source = RGBLuminanceSource(width, height, pixels)
                val code = try { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))) }
                    catch (_: com.google.zxing.ReaderException) { throw AssertionError("QR cannot decode at ${width}x$height pixels, rotation $rotation") }
                assertEquals("QR must decode at ${width}x$height pixels", invitation, code.text)
                if (bitmap !== original) bitmap.recycle()
            }
        } finally { original.recycle() }
    }

    @Test
    fun pairDownloadPersistAndRejectWrongCertificate() = runBlocking {
        // Only runs when explicitly given a short-lived invitation from an isolated desktop profile.
        val invitation = InstrumentationRegistry.getArguments().getString("pairing")
        assumeTrue("A desktop pairing invitation is required", !invitation.isNullOrBlank())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "pc-connection-instrumentation"
        val store = ConnectionStore(context, name)
        store.clear()
        try {
            val client = SyncClient(context, name)
            client.pair(invitation!!)
            assertNotNull(client.connection)
            assertTrue(client.downloadTest().contains("SHA-256 일치"))
            val restored = SyncClient(context, name)
            assertTrue(restored.downloadTest().contains("SHA-256 일치"))
            verifyMusicAndBackgroundPlayback(restored)
            val valid = restored.connection!!
            store.save(valid.copy(fingerprint = "0".repeat(64)).json())
            try {
                SyncClient(context, name).downloadTest()
                fail("A different certificate must be rejected")
            } catch (_: SSLException) {
                // The production TLS path must reject the mismatched pin.
            }
            val unrelated = InstrumentationRegistry.getArguments().getString("unrelatedCertificate")
                ?: error("An unrelated test certificate is required")
            val unrelatedHash = MessageDigest.getInstance("SHA-256")
                .digest(Base64.decode(unrelated, Base64.NO_WRAP)).joinToString("") { "%02x".format(it) }
            store.save(valid.copy(certificate = unrelated, fingerprint = unrelatedHash).json())
            try {
                SyncClient(context, name).downloadTest()
                fail("TLS must reject a server outside the paired trust anchor")
            } catch (_: SSLException) {
                // Correctly hashed, unrelated trust anchor must fail Android's TLS validation.
            }
        } finally { store.clear() }
    }

    private suspend fun verifyMusicAndBackgroundPlayback(client: SyncClient) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".verification")) { "Music tests require the isolated verification app" }
        val store = LibraryStore(context)
        val json = client.library().put("syncedAt", System.currentTimeMillis())
        val library = MusicLibrary.parse(json)
        assertEquals(1, library.tracks.size)
        assertEquals(listOf("connection-check", "connection-check"), library.playlists.single().trackIds)
        assertTrue("connection-check" in library.favorites)
        val track = library.tracks.single()
        client.downloadMusic(track, library.revision, store) { }
        assertTrue(store.ready(track))
        val hash = MessageDigest.getInstance("SHA-256").digest(store.musicFile(track).readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(track.hash, hash)
        store.musicFile(track).delete()
        try {
            client.downloadMusic(track, library.revision, store) { received ->
                if (received >= 65536) throw kotlinx.coroutines.CancellationException("fixture interruption")
            }
            fail("The transfer must be interrupted")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        val partial = java.io.File(store.musicFile(track).path + ".part")
        assertTrue(partial.length() in 1 until track.size)
        client.downloadMusic(track, library.revision, store) { }
        assertTrue(store.ready(track)); assertTrue(!partial.exists())
        store.save(json)
        assertEquals(library.tracks, store.load().tracks)
        val again = MusicLibrary.parse(client.library())
        assertEquals(library.revision, again.revision)
        assertTrue(again.tracks.all(store::ready))

        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaController>
        instrumentation.runOnMainSync { future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        val controller = future.get(15, TimeUnit.SECONDS)
        try {
            instrumentation.runOnMainSync {
                controller.volume = 0f
                controller.setMediaItems(listOf(MediaItem.Builder().setMediaId(track.id).build(), MediaItem.Builder().setMediaId(track.id).build()))
                controller.repeatMode = Player.REPEAT_MODE_OFF
                controller.shuffleModeEnabled = false
                controller.prepare(); controller.play()
            }
            eventually { var ready = false; instrumentation.runOnMainSync { ready = controller.isPlaying && controller.currentPosition > 100 }; ready }
            instrumentation.runOnMainSync { activity.moveTaskToBack(true) }
            val notifications = context.getSystemService(NotificationManager::class.java)
            eventually { notifications.activeNotifications.any { it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) } }
            val notification = notifications.activeNotifications.first { it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) }.notification
            val token = notification.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, PlatformSession.Token::class.java)!!
            val platform = PlatformController(context, token)
            eventually { platform.playbackState?.customActions?.map { it.action }?.containsAll(listOf(PlaybackService.SHUFFLE, PlaybackService.REPEAT)) == true }
            assertTrue(platform.playbackState!!.customActions.map { it.action }.containsAll(listOf(PlaybackService.SHUFFLE, PlaybackService.REPEAT)))
            platform.transportControls.sendCustomAction(PlaybackService.SHUFFLE, Bundle.EMPTY)
            eventually { var enabled = false; instrumentation.runOnMainSync { enabled = controller.shuffleModeEnabled }; enabled }
            platform.transportControls.sendCustomAction(PlaybackService.SHUFFLE, Bundle.EMPTY)
            eventually { var disabled = false; instrumentation.runOnMainSync { disabled = !controller.shuffleModeEnabled }; disabled }
            for (expected in listOf(Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF)) {
                platform.transportControls.sendCustomAction(PlaybackService.REPEAT, Bundle.EMPTY)
                eventually { var mode = -1; instrumentation.runOnMainSync { mode = controller.repeatMode }; mode == expected }
                val name = when (expected) { Player.REPEAT_MODE_ALL -> "전체 반복"; Player.REPEAT_MODE_ONE -> "한 곡 반복"; else -> "반복 꺼짐" }
                eventually { platform.playbackState?.customActions?.any { it.action == PlaybackService.REPEAT && it.name.toString() == name } == true }
            }
            platform.transportControls.skipToNext()
            eventually { var index = -1; instrumentation.runOnMainSync { index = controller.currentMediaItemIndex }; index == 1 }
            platform.transportControls.pause()
            eventually { var paused = false; instrumentation.runOnMainSync { paused = !controller.isPlaying }; paused }
            platform.transportControls.play()
            eventually { var playing = false; instrumentation.runOnMainSync { playing = controller.isPlaying }; playing }
            instrumentation.runOnMainSync { assertEquals(2, controller.mediaItemCount); assertEquals(track.id, controller.currentMediaItem?.mediaId) }
        } finally {
            instrumentation.runOnMainSync { controller.pause(); controller.volume = 1f; controller.release(); activity.finish() }
            context.stopService(Intent(context, PlaybackService::class.java))
        }
    }

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 12000
        while (System.currentTimeMillis() < deadline) { if (condition()) return; Thread.sleep(100) }
        assertTrue("Timed out waiting for playback/notification state", condition())
    }
}
