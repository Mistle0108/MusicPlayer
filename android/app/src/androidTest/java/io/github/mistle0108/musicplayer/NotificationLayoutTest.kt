package io.github.mistle0108.musicplayer

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.media.session.MediaController as PlatformController
import android.media.session.MediaSession as PlatformSession
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NotificationLayoutTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).close(); Thread.sleep(600) }
    private fun eventually(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10000
        while (System.currentTimeMillis() < end) { if (condition()) return; Thread.sleep(100) }
        assertTrue("Timed out waiting for notification", condition())
    }
    private fun controls(): Map<String, Rect> {
        val found = linkedMapOf<String, Rect>()
        fun visit(node: AccessibilityNodeInfo) {
            val label = node.contentDescription?.toString() ?: ""
            val lower = label.lowercase()
            val key = when {
                label.contains("셔플") -> "shuffle"
                label.contains("반복") -> "repeat"
                label.contains("이전") || lower.contains("previous") -> "previous"
                label.contains("다음") || lower.contains("next") -> "next"
                label == "재생" || label == "일시정지" || label == "일시중지" || lower == "play" || lower == "pause" -> "play"
                else -> null
            }
            if (key != null && node.isVisibleToUser) found[key] = Rect().also(node::getBoundsInScreen)
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        instrumentation.uiAutomation.rootInActiveWindow?.let(::visit)
        return found
    }
    private fun fixtureVisible(): Boolean {
        fun contains(node: AccessibilityNodeInfo): Boolean {
            if (node.text?.contains("알림 버튼 검증") == true && node.isVisibleToUser) return true
            for (i in 0 until node.childCount) if (node.getChild(i)?.let(::contains) == true) return true
            return false
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::contains) == true
    }
    private fun tap(role: String) {
        val box = controls()[role] ?: error("Missing notification control: $role")
        shell("input tap ${box.centerX()} ${box.centerY()}")
    }
    private fun capture(name: String) {
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(instrumentation.targetContext.filesDir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    private fun textNodes(text: String): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.text?.toString() == text && node.isVisibleToUser) found.add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        instrumentation.uiAutomation.rootInActiveWindow?.let(::visit)
        return found
    }

    @Test
    fun notificationButtonsStayInPlaceWhenTogglingModes() {
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".verification"))
        // Generated silence in the isolated app; no PC connection or personal library is required.
        val wav = ByteBuffer.allocate(44 + 22050 * 2 * 120).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(wav.capacity() - 8).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(22050).putInt(44100).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(wav.capacity() - 44)
        val bytes = wav.array()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val track = JSONObject().put("id", "notification-fixture").put("title", "알림 버튼 검증").put("artist", "테스트")
            .put("duration", 120).put("size", bytes.size).put("sha256", hash)
        val second = JSONObject(track.toString()).put("id", "notification-second").put("title", "알림 버튼 검증 두 번째 곡")
        val third = JSONObject(track.toString()).put("id", "notification-third").put("title", "알림 버튼 검증 아주 긴 제목의 세 번째 곡 화면 안에서 두 줄로 표시되는지 확인합니다")
        val json = JSONObject().put("serverId", "fixture").put("revision", hash).put("tracks", JSONArray().put(track).put(second).put(third))
            .put("playlists", JSONArray()).put("favorites", JSONArray())
        val store = LibraryStore(context)
        store.save(json)
        store.musicFile(MusicLibrary.parse(json).tracks.first()).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaController>
        instrumentation.runOnMainSync { future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        val player = future.get(15, TimeUnit.SECONDS)
        try {
            instrumentation.runOnMainSync {
                player.volume = 0f
                player.setMediaItems(List(1) { MediaItem.Builder().setMediaId("notification-fixture").build() }, 0, 0)
                player.shuffleModeEnabled = false; player.repeatMode = Player.REPEAT_MODE_OFF
                player.prepare(); player.play()
            }
            eventually { var playing = false; instrumentation.runOnMainSync { playing = player.isPlaying }; playing }
            val ids = listOf("notification-fixture", "notification-second", "notification-third")
            fun expectId(id: String) = eventually {
                var matches = false
                instrumentation.runOnMainSync { matches = player.currentMediaItem?.mediaId == id && player.isPlaying }
                matches
            }
            fun setThree(index: Int = 0) { instrumentation.runOnMainSync {
                player.setMediaItems(ids.map { MediaItem.Builder().setMediaId(it).build() }, index, 0)
                player.prepare(); player.play()
            }; expectId(ids[index]) }
            setThree()
            eventually { textNodes("알림 버튼 검증").isNotEmpty() }
            val mini = Rect().also(textNodes("알림 버튼 검증").last()::getBoundsInScreen)
            shell("input tap ${mini.centerX()} ${mini.centerY()}")
            eventually { textNodes("지금 재생 중").isNotEmpty() && controls().containsKey("previous") }
            tap("next"); expectId(ids[1])
            tap("next"); expectId(ids[2])
            tap("next"); expectId(ids[0])
            tap("previous"); expectId(ids[2])
            instrumentation.runOnMainSync { player.pause(); player.seekTo(8000) }
            tap("previous"); expectId(ids[1])
            instrumentation.runOnMainSync { player.repeatMode = Player.REPEAT_MODE_ONE }
            tap("next"); expectId(ids[2])
            instrumentation.runOnMainSync { assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode); player.shuffleModeEnabled = true }
            tap("next")
            eventually { var moved = false; instrumentation.runOnMainSync { moved = player.currentMediaItem?.mediaId != ids[2] }; moved }
            tap("previous"); expectId(ids[2])
            capture("navigation-player")
            var queueBox: Rect? = null; var sliderBox: Rect? = null
            fun inspect(node: AccessibilityNodeInfo) {
                assertFalse("Now playing must not scroll vertically", node.isScrollable)
                val label = node.contentDescription?.toString() ?: ""
                if (label.startsWith("재생 대기열")) queueBox = Rect().also(node::getBoundsInScreen)
                if (label == "재생 위치") sliderBox = Rect().also(node::getBoundsInScreen)
                for (i in 0 until node.childCount) node.getChild(i)?.let(::inspect)
            }
            instrumentation.uiAutomation.rootInActiveWindow?.let(::inspect)
            assertNotNull(queueBox); assertNotNull(sliderBox)
            assertTrue("Queue icon must be above the progress bar", queueBox!!.bottom <= sliderBox!!.top)
            assertTrue("Queue icon must be on the right", queueBox!!.centerX() > sliderBox!!.centerX())
            instrumentation.runOnMainSync {
                player.setMediaItem(MediaItem.Builder().setMediaId(ids[0]).build())
                player.repeatMode = Player.REPEAT_MODE_OFF; player.shuffleModeEnabled = false
                player.prepare(); player.play()
            }
            expectId(ids[0])
            instrumentation.runOnMainSync { activity.moveTaskToBack(true) }
            val manager = context.getSystemService(NotificationManager::class.java)
            eventually { manager.activeNotifications.any { it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) } }
            val token = manager.activeNotifications.first { it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) }.notification.extras
                .getParcelable(Notification.EXTRA_MEDIA_SESSION, PlatformSession.Token::class.java)!!
            val platform = PlatformController(context, token)
            shell("cmd statusbar expand-settings")
            if (!fixtureVisible()) shell("input swipe 250 1800 850 1800 250")
            if (!fixtureVisible()) shell("input swipe 850 1800 250 1800 250")
            assertTrue("The test media card must be selected", fixtureVisible())
            capture("notification-initial")
            eventually { controls().keys.containsAll(listOf("shuffle", "repeat", "play")) }
            val initial = controls()
            val records = JSONArray().put(JSONObject(initial.mapValues { it.value.toShortString() }))
            repeat(3) { cycle ->
                tap("shuffle")
                eventually { var state = false; instrumentation.runOnMainSync { state = player.shuffleModeEnabled }; state == (cycle % 2 == 0) }
                tap("repeat")
                val expected = listOf(Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF)[cycle]
                eventually { var state = -1; instrumentation.runOnMainSync { state = player.repeatMode }; state == expected }
                Thread.sleep(800)
                val after = controls()
                records.put(JSONObject(after.mapValues { it.value.toShortString() }))
                File(context.filesDir, "notification-layout.json").writeText(records.toString())
                instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                    File(context.filesDir, "notification-$cycle.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                assertEquals("Control positions changed after mode toggle: $records", initial, after)
                assertEquals(4, platform.playbackState!!.customActions.size)
            }
            instrumentation.runOnMainSync {
                player.shuffleModeEnabled = false
                player.setMediaItems(ids.map { MediaItem.Builder().setMediaId(it).build() }, 0, 0)
                player.prepare(); player.play()
            }
            Thread.sleep(800)
            assertEquals("Queue beginning must keep the same slots", initial, controls())
            tap("next")
            eventually { var index = -1; instrumentation.runOnMainSync { index = player.currentMediaItemIndex }; index == 1 }
            expectId(ids[1])
            instrumentation.runOnMainSync { player.seekToDefaultPosition(2) }
            Thread.sleep(800)
            assertEquals("Queue ending must keep the same slots", initial, controls())
            tap("next"); expectId(ids[0])
            tap("previous"); expectId(ids[2])
            instrumentation.runOnMainSync { player.pause(); player.seekTo(8000) }
            tap("previous"); expectId(ids[1])
            tap("repeat"); tap("next"); expectId(ids[2])
            tap("repeat"); tap("next"); expectId(ids[0])
            assertEquals("Wrapping the queue must keep the same slots", initial, controls())
        } finally {
            shell("cmd statusbar collapse")
            instrumentation.runOnMainSync { player.pause(); player.release(); activity.finish() }
            context.stopService(Intent(context, PlaybackService::class.java))
        }
    }
}
