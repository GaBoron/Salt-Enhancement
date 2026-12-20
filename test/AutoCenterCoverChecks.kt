package dev.gaboron.enhancement.player

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.lang.reflect.ParameterizedType

// Exercise the installed SPW document model and native visibility switch in a separate JVM.
// Stand in for the two player flows so this never starts the audio service.
fun main() = runBlocking {
    withContext(Dispatchers.Main.immediate) {
        val item = Class.forName("com.xuncorp.pisces.PiscesMediaItem").constructors.single()
        fun track(id: String) = item.newInstance(id, "same title", "", "", "", "")
        val result = Class.forName("com.xuncorp.voxzen.service.PlaybackLyricsContent").constructors.single()
        val document = result.parameterTypes[1].getConstructor(String::class.java, List::class.java)
        val lines = document.genericParameterTypes[1] as ParameterizedType
        val line = (lines.actualTypeArguments.single() as Class<*>).constructors.single()
            .newInstance(1000L, 2000L, emptyList<Any>(), "")
        fun lyrics(id: String?, text: String = "", timed: Boolean = false) = result.newInstance(
            id, document.newInstance(text, if (timed) listOf(line) else emptyList<Any>())
        )

        val config = Class.forName("com.xuncorp.voxzen.util.AppConfig")
        val settings = config.getField("INSTANCE").get(null)
        val read = config.getMethod("getPlaybackScreenLyricsVisible")
        fun manual(visible: Boolean) {
            config.getMethod("updatePlaybackScreenLyricsVisible", Boolean::class.java).invoke(settings, visible)
        }
        val media = MutableStateFlow<Any?>(null)
        val content = MutableStateFlow(lyrics(null))
        val warnings = mutableListOf<String>()
        var subscriptions = 0
        val feature = AutoCenterCover({ warnings.add(it) }, { media }) {
            subscriptions++
            content
        }
        suspend fun expect(visible: Boolean, reason: String) {
            // In the app Compose delivers the snapshot notifications each frame.
            repeat(8) {
                Snapshot.sendApplyNotifications()
                yield()
            }
            check(warnings.isEmpty()) { warnings }
            check(read.invoke(settings) == visible) { reason }
        }

        feature.configure(true)
        expect(true, "Nothing playing")
        check(subscriptions == 0)
        media.value = track("a")
        expect(true, "No loaded document yet")
        content.value = lyrics("previous")
        expect(true, "Stale empty document hid the current song")
        content.value = lyrics("a", "  ")
        expect(false, "Blank lyrics should center the cover")
        content.value = lyrics("a", "plain text")
        expect(true, "Untimed lyrics arrived on the same song")
        content.value = lyrics("a")
        expect(false, "Lyrics were removed")
        media.value = track("b")
        content.value = lyrics("a", "stale")
        expect(false, "Late result from the previous song")
        content.value = lyrics("b", timed = true)
        expect(true, "A timed document can have no plain text")
        manual(false)
        content.value = lyrics("b")
        expect(false, "Keep a pre-existing manual choice")
        content.value = lyrics("b", "text")
        expect(false, "Must not restore a manually hidden panel")
        manual(true)
        content.value = lyrics("b")
        expect(false, "Auto hide after lyrics disappear")
        manual(true)
        expect(true, "Do not undo a manual reveal")
        feature.configure(true)
        expect(true, "An unrelated settings change must not reapply the automatic layout")
        check(subscriptions == 1)
        manual(false)
        expect(false, "Manual hide after a reveal")
        feature.configure(false)
        expect(false, "Disabling must respect manual changes")

        manual(true)
        feature.configure(true)
        expect(false, "Enabling while a song is already loaded")
        media.value = null
        expect(true, "Empty queue should release the layout")
        media.value = track("c")
        content.value = lyrics("c")
        expect(false, "New song without lyrics")
        feature.configure(false)
        feature.configure(true)
        expect(false, "Immediate re-enable should take ownership after the old observer exits")
        feature.close()
        expect(true, "Stopping must release an automatic hide")
        println("Checked SPW native lyrics visibility, stale loads, plain and timed lyrics, manual toggles and disable")
    }
}
