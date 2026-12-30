@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class,
)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Surface
import com.moriafly.salt.ui.Text
import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestPluginSettings
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.WorkshopUi
import dev.gaboron.enhancement.ui.checkWorkshopSites
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import java.lang.reflect.ParameterizedType

fun main() = runBlocking {
    checkLyricLookup()
    checkFormatSeekTime()
    checkSeekPreviewSetting()
    checkSeekPreviewPopup()
    println("Seek preview lyrics lookup, formatting, settings and native popup rendering passed")
}

private fun checkLyricLookup() {
    check(findLyricAt(LyricTimeline(emptyList()), 1_000) == null)
    check(findLyricAt(LyricTimeline(listOf(TimedLyricLine(1_000, 4_000, "A"))), -1) == null)
    check(findLyricAt(LyricTimeline(listOf(TimedLyricLine(1_000, 4_000, "A"))), 999) == null)

    val timed = LyricTimeline(listOf(
        TimedLyricLine(1_000, 4_000, "First"),
        TimedLyricLine(4_000, 7_000, "Second"),
        TimedLyricLine(7_000, 10_000, ""),
        TimedLyricLine(12_000, 15_000, "Third"),
    ))
    check(findLyricAt(timed, 1_000) == "First")
    check(findLyricAt(timed, 3_999) == "First")
    check(findLyricAt(timed, 4_000) == "Second")
    check(findLyricAt(timed, 7_000) == null) // Explicit blank cue.
    check(findLyricAt(timed, 10_500) == null) // Interlude gap.
    check(findLyricAt(timed, 12_000) == "Third")
    check(findLyricAt(timed, 15_000) == null) // After last cue ends.

    val ties = LyricTimeline(listOf(
        TimedLyricLine(1_000, 4_000, ""),
        TimedLyricLine(1_000, 4_000, "Lead"),
        TimedLyricLine(1_000, 4_000, "Harmony"),
    ))
    check(findLyricAt(ties, 2_000) == "Lead")

    val overlap = LyricTimeline(listOf(
        TimedLyricLine(1_000, 8_000, "Main"),
        TimedLyricLine(4_000, 6_000, "Echo"),
    ))
    check(findLyricAt(overlap, 3_000) == "Main")
    check(findLyricAt(overlap, 5_000) == "Echo")
    check(findLyricAt(overlap, 7_000) == "Main")

    val masked = LyricTimeline(listOf(
        TimedLyricLine(0, 12_000, "Main"),
        TimedLyricLine(1_000, 2_000, "Echo"),
        TimedLyricLine(4_000, 5_000, ""),
        TimedLyricLine(6_000, 7_000, "Last"),
    ))
    check(findLyricAt(masked, 11_999) == "Main")
    check(findLyricAt(masked, 4_500) == null)
    check(findLyricAt(masked, 5_000) == "Main")

    val unterminated = LyricTimeline(listOf(
        TimedLyricLine(1_000, 1_000, "Start"),
        TimedLyricLine(3_000, 5_000, "Timed"),
    ))
    check(findLyricAt(unterminated, 2_000) == "Start")
    check(findLyricAt(unterminated, 4_000) == "Timed")
    check(findLyricAt(unterminated, 6_000) == null)

    val unterminatedTail = LyricTimeline(listOf(
        TimedLyricLine(1_000, 1_000, "Start"),
        TimedLyricLine(3_000, 3_000, ""),
        TimedLyricLine(5_000, 5_000, "Finale"),
    ))
    check(findLyricAt(unterminatedTail, 2_000) == "Start")
    check(findLyricAt(unterminatedTail, 4_000) == null)
    check(findLyricAt(unterminatedTail, 9_000) == "Finale")
}

private fun checkFormatSeekTime() {
    check(formatSeekTime(-500) == "00:00")
    check(formatSeekTime(0) == "00:00")
    check(formatSeekTime(59_999) == "00:59")
    check(formatSeekTime(60_000) == "01:00")
    check(formatSeekTime(3_600_000) == "01:00:00")
    check(formatSeekTime(3_723_500) == "01:02:03")
}

private fun checkSeekPreviewSetting() {
    val feature = SeekPreviewLyrics.resolve(WorkshopApi::class.java)
    val hooks = TestUiRegistrar(emptySet(), observers = setOf(feature.surfaceSite), methods = setOf(feature.hoverStateFactory))
    val settings = TestPluginSettings(hooks)
    WorkshopApi.instance = settings
    val plugin = EnhancementPlugin(PluginContext("test.seek.lyrics", "1", ".", "1.20.0", Channel.Steam))
    plugin.start()
    try {
        check(hooks.registered.isEmpty() && hooks.hookedMethods.isEmpty())
        settings.change("seek_preview_lyrics" to true)
        check(hooks.registered.keys == setOf(feature.surfaceSite))
        check(hooks.hookedMethods.keys == setOf(feature.hoverStateFactory))
        check(settings.permissionChecks == 1)
        settings.hookGranted = false
        settings.change("seek_preview_lyrics" to true, "player_bar_progress" to true)
        check(settings.permissionChecks == 2)
        check(settings.notices.single().contains("Hook"))
        check(hooks.registered.isEmpty() && hooks.hookedMethods.isEmpty())
        settings.hookGranted = true
        repeat(2) { settings.change("seek_preview_lyrics" to true) }
        check(hooks.registered.keys == setOf(feature.surfaceSite))
        check(hooks.hookedMethods.keys == setOf(feature.hoverStateFactory))
        settings.change()
        check(hooks.registered.isEmpty() && hooks.hookedMethods.isEmpty())
        settings.change("seek_preview_lyrics" to true)
        check(hooks.registered.keys == setOf(feature.surfaceSite))
        check(hooks.hookedMethods.keys == setOf(feature.hoverStateFactory))
    } finally {
        plugin.stop()
    }
    check(hooks.registered.isEmpty() && hooks.hookedMethods.isEmpty())
}

@Suppress("UNCHECKED_CAST")
private suspend fun checkSeekPreviewPopup() {
    val documents = MutableStateFlow<Any?>(null)
    val feature = SeekPreviewLyrics.resolve(WorkshopApi::class.java) { documents }
    checkWorkshopSites(after = listOf(feature.surfaceSite))
    WorkshopUi.checkMethods(feature.hoverStateFactory)

    fun row(start: Long, end: Long, text: String) = dev.gaboron.enhancement.ui.TestLyricsHost.line(start, end, text)
    fun publish(id: String, vararg rows: Any) {
        documents.value = dev.gaboron.enhancement.ui.TestLyricsHost.content(id, rows = rows.toList())
    }

    val stateType = feature.hoverStateFactory.returnType
    val stateCtor = stateType.constructors.single().apply { isAccessible = true }
    val geometryType = stateCtor.parameterTypes.last()
    val geometryCtor = geometryType.getConstructor(Float::class.java, Long::class.java, Float::class.java, Byte::class.java)
        .apply { isAccessible = true }
    fun hoverState(timeMs: Long, x: Float = 200f): Any {
        val offset = Offset(x, 60f)
        val packed = offset.javaClass.getMethod("unbox-impl").invoke(offset) as Long
        val geometry = geometryCtor.newInstance(0.5f, packed, 100f, 0.toByte())
        return when (stateCtor.parameterCount) {
            2 -> stateCtor.newInstance(timeMs, geometry)
            3 -> stateCtor.newInstance(timeMs, 60_000L, geometry)
            else -> error("Unexpected hover state constructor: $stateCtor")
        }
    }

    val ui = DesktopUi(WorkshopApi::class.java, "player.mini")
    val hazeLocal = with(ui) {
        marked("MiniTimeHoverPopup.<anonymous>").calls().single {
            it.owner().asInternalName().startsWith("com/xuncorp/voxzen/ui/component/") &&
                it.type().stringValue().endsWith(")Landroidx/compose/ui/Modifier;")
        }.target().declaringClass.methods.single { it.returnType == ProvidableCompositionLocal::class.java }
            .invoke(null) as ProvidableCompositionLocal<Any>
    }
    val hazeState = Class.forName("dev.chrisbanes.haze.HazeState").getConstructor().newInstance()

    var currentMs by mutableStateOf<Long?>(null)
    val scene = ImageComposeScene(480, 120, Density(1f)) {
        CompositionLocalProvider(hazeLocal provides hazeState) {
            currentMs?.let { ms ->
                Box {
                    Surface(modifier = Modifier) {
                        Text(
                            text = formatSeekTime(ms),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            color = SaltTheme.colors.text,
                            style = SaltTheme.textStyles.sub,
                        )
                    }
                    feature.AfterSurface(Modifier)
                }
            }
        }
    }

    fun renderPixels(): List<Int> {
        repeat(3) { scene.render().close() }
        return scene.render().use { image ->
            Bitmap.makeFromImage(image).use { bmp ->
                List(480 * 120) { i -> bmp.getColor(i % 480, i / 480) }
            }
        }
    }

    fun referencePixels(timeMs: Long): List<Int> {
        val ref = ImageComposeScene(480, 120, Density(1f)) {
            Box {
                Surface(modifier = Modifier) {
                    Text(
                        text = formatSeekTime(timeMs),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        color = SaltTheme.colors.text,
                        style = SaltTheme.textStyles.sub,
                    )
                }
            }
        }
        return try {
            repeat(3) { ref.render().close() }
            ref.render().use { image ->
                Bitmap.makeFromImage(image).use { bmp ->
                    List(480 * 120) { i -> bmp.getColor(i % 480, i / 480) }
                }
            }
        } finally {
            ref.close()
        }
    }

    fun texts(): List<String> {
        repeat(3) { scene.render().close() }
        return scene.semanticsOwners.flatMap { owner ->
            owner.getAllSemanticsNodes(mergingEnabled = false)
                .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { s -> s.text } }
        }
    }

    try {
        loadTrack("测试歌曲", "测试歌手", id = "song-1")
        publish(
            "song-1",
            row(10_000, 15_000, "  第一句歌词  "),
            row(15_000, 20_000, "第二句歌词"),
            row(25_000, 35_000, "这是一句非常非常长的测试歌词用来确认气泡宽度限制和省略号渲染是否正常"),
        )
        check(texts().isEmpty())
        check(documents.subscriptionCount.value == 0)

        currentMs = 12_000
        feature.recordHoverState(hoverState(12_000))
        withTimeout(3000) {
            while (documents.subscriptionCount.value == 0) {
                scene.render().close()
                delay(5)
            }
        }
        val lyricFrame = renderPixels()
        check(lyricFrame != referencePixels(12_000)) { "Lyric bubble did not replace the native surface pixels" }
        check(texts().containsAll(listOf("第一句歌词", "00:12"))) { "Unexpected lyric bubble: ${texts()}" }

        currentMs = 16_500
        feature.recordHoverState(hoverState(16_500))
        check(texts().containsAll(listOf("第二句歌词", "00:16"))) { "Did not update on hover move: ${texts()}" }

        // Intro -> exact native time-only surface pixels.
        currentMs = 5_000
        feature.recordHoverState(hoverState(5_000))
        check(renderPixels() == referencePixels(5_000)) { "Intro did not match native time-only pixels" }

        // Interlude -> exact native time-only surface pixels.
        currentMs = 22_000
        feature.recordHoverState(hoverState(22_000))
        check(renderPixels() == referencePixels(22_000)) { "Interlude did not match native time-only pixels" }

        // Long lyric renders cleanly without overflowing or throwing.
        currentMs = 28_000
        feature.recordHoverState(hoverState(28_000))
        check(renderPixels() != referencePixels(28_000))

        // Reload lyrics while popup remains open.
        publish("song-1", row(25_000, 35_000, "重新加载的歌词"))
        delay(20)
        check(texts().containsAll(listOf("重新加载的歌词", "00:28"))) { "Did not react to lyrics reload: ${texts()}" }

        // Stale lyrics document for a previous song must not leak through.
        loadTrack("第二首歌", "乙", id = "song-2")
        delay(20)
        check(renderPixels() == referencePixels(28_000)) { "Stale lyrics leaked after track change" }

        // Hide popup -> unsubscribes immediately.
        currentMs = null
        feature.recordHoverState(null)
        withTimeout(3000) {
            while (documents.subscriptionCount.value != 0) {
                scene.render().close()
                delay(5)
            }
        }
        check(texts().isEmpty())

        // Restore a valid lyric doc and verify close() restores native surface pixels.
        publish("song-2", row(10_000, 20_000, "不应显示"))
        currentMs = 12_000
        feature.recordHoverState(hoverState(12_000))
        check(renderPixels() != referencePixels(12_000))
        feature.close()
        check(renderPixels() == referencePixels(12_000)) { "Disable did not restore native surface pixels" }
    } finally {
        feature.close()
        scene.close()
        loadTrack(null)
    }
}
