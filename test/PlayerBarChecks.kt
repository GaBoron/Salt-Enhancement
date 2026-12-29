@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestNavigation
import dev.gaboron.enhancement.ui.TestPluginSettings
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.checkWorkshopSites
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import org.jetbrains.skia.Bitmap
import java.lang.reflect.Proxy
import kotlin.math.roundToInt

fun main() = runBlocking {
    checkVolumeDevices()
    checkDeviceVolumeMemory()
    checkSmoothProgress()
    val navigation = TestNavigation()
    val events = navigation.navigator.javaClass.methods.single { it.name.startsWith("getPlayerSheetEvents") }
        .invoke(navigation.navigator) as Flow<*>
    val requests = mutableListOf<String>()
    val collector = launch(start = CoroutineStart.UNDISPATCHED) {
        events.collect { requests += (it as Enum<*>).name }
    }
    try {
        checkBarProgressFormat()
        checkMenu(navigation, requests, width = 320, density = 1f)
        checkMenu(navigation, requests, width = 200, density = 1.25f)
        checkBarProgress(navigation, requests)
        checkBarExpandedArtist()
        checkExpandedBarBothLinesMarquee()
        checkPlayerBarText(navigation, menuViewModelOwner(), scale = 1f)
        checkPlayerBarText(navigation, menuViewModelOwner(), scale = 1.25f)
        checkBarGapSetting()
    } finally {
        collector.cancel()
    }
}

private fun checkBarProgressFormat() {
    check(formatBarProgress(0, 0) == null)
    check(formatBarProgress(1000, -500) == null)
    check(formatBarProgress(-1, 225_000) == null)
    check(formatBarProgress(0, 225_000) == "00:00 / 03:45")
    check(formatBarProgress(83_900, 225_000) == "01:23 / 03:45")
    check(formatBarProgress(230_000, 225_000) == "03:45 / 03:45")
    check(formatBarProgress(5_000, 3_600_000) == "00:00:05 / 01:00:00")
    check(formatBarProgress(3_723_000, 5_400_000) == "01:02:03 / 01:30:00")
}

@Suppress("UNCHECKED_CAST")
private suspend fun checkBarProgress(navigation: TestNavigation, requests: List<String>) {
    val gap = PlayerBarGap.resolve(WorkshopApi::class.java)
    gap.clickToOpen = false
    gap.showProgress = true
    val ui = DesktopUi(WorkshopApi::class.java, "player.mini")
    val capsuleLocal = with(ui) {
        marked("MiniPlayerCoverItem").calls().single {
            it.owner().asInternalName().startsWith("com/xuncorp/voxzen/ui/player/mini/") &&
                it.type().equalsString("()Landroidx/compose/runtime/ProvidableCompositionLocal;")
        }.target().invoke(null) as ProvidableCompositionLocal<Any>
    }
    val geometryType = with(ui) { marked("rememberMiniPlayerCapsuleGeometry").target().returnType }
    val floatingGeometry = geometryType.constructors.single().newInstance(1f, true, 0f, 0.toByte())
    val dockedGeometry = geometryType.constructors.single().newInstance(0f, false, 0f, 0.toByte())
    var floating by mutableStateOf(true)
    val player = LocalPlayer()
    val progress = PlaybackProgress()
    val owner = menuViewModelOwner()
    var width by mutableIntStateOf(320)
    var controlsAlpha by mutableFloatStateOf(1f)
    val height = 56
    val scene = ImageComposeScene(320, height, Density(1f)) {
        val geometry = if (floating) floatingGeometry else dockedGeometry
        CompositionLocalProvider(navigation.local provides navigation.navigator, owner, capsuleLocal provides geometry) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(width.dp).fillMaxHeight()) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        gap.TrailingContent(listOf({ controlsAlpha }, Modifier.weight(1f)))
                    }
                }
            }
        }
    }
    fun texts(areaWidth: Int): List<String> {
        repeat(3) { scene.render().close() }
        return scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            .filter { it.boundsInRoot.left < areaWidth }
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { s -> s.text } }
    }
    fun gapInkBounds(areaWidth: Int): Pair<Int, Int>? = scene.render().use { image ->
        Bitmap.makeFromImage(image).use { bmp ->
            var minX = Int.MAX_VALUE
            var maxX = -1
            for (y in 0 until height) for (x in 0 until areaWidth) {
                if (bmp.getColor(x, y) ushr 24 > 10) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
            if (maxX < 0) null else minX to maxX
        }
    }
    fun gapInkCount(areaWidth: Int): Int = if (gapInkBounds(areaWidth) == null) 0 else 1
    suspend fun click(x: Float) {
        val point = Offset(x, height / 2f)
        scene.sendPointerEvent(
            PointerEventType.Press, point,
            buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary
        )
        scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Primary)
        yield()
    }
    suspend fun publish(id: String, position: Long, duration: Long) {
        player.publish(id, position, duration, playing = true)
        withTimeout(3000) { while (!player.current(id, position, duration)) delay(5) }
    }
    val before = requests.size
    try {
        val gapWidth = 320 - (3 * 48 + 8)
        loadTrack(null)
        check(texts(gapWidth).isEmpty() && gapInkCount(gapWidth) == 0) { "Progress shown without a track" }
        publish("p1", 0, 0)
        check(texts(gapWidth).isEmpty() && gapInkCount(gapWidth) == 0) { "Progress shown with unknown duration" }
        publish("p1", 83_000, 225_000)
        check(texts(gapWidth) == listOf("01:23 / 03:45")) { "Unexpected progress text: ${texts(gapWidth)}" }
        val bounds = checkNotNull(gapInkBounds(gapWidth)) { "Progress text was not drawn" }
        val inkCenter = (bounds.first + bounds.second) / 2f
        val expectedCenter = gapWidth / 2f
        check(kotlin.math.abs(inkCenter - expectedCenter) <= 2f) {
            "Progress text not centered in capsule mode: bounds=$bounds, center=$inkCenter, expected=$expectedCenter"
        }

        floating = false
        repeat(3) { scene.render().close() }
        val dockedBounds = checkNotNull(gapInkBounds(gapWidth)) { "Progress text was not drawn in docked mode" }
        check(dockedBounds.second in (gapWidth - 12)..(gapWidth - 6)) {
            "Progress text not right-aligned in docked mode: bounds=$dockedBounds, gapWidth=$gapWidth"
        }

        floating = true
        repeat(3) { scene.render().close() }
        val restoredBounds = checkNotNull(gapInkBounds(gapWidth))
        check(restoredBounds == bounds) {
            "Progress text did not return to center in capsule mode: $restoredBounds vs $bounds"
        }
        publish("p1", 84_500, 225_000)
        check(texts(gapWidth) == listOf("01:24 / 03:45"))
        click(expectedCenter)
        check(requests.size == before) { "Opened player when clickToOpen was false" }

        gap.clickToOpen = true
        repeat(3) { scene.render().close() }
        click(expectedCenter)
        check(requests.drop(before) == listOf("Expand")) { "Clicking progress did not open player" }
        check(texts(gapWidth) == listOf("01:24 / 03:45"))

        publish("p2", 3_723_000, 5_400_000)
        check(texts(gapWidth) == listOf("01:02:03 / 01:30:00"))

        controlsAlpha = 0f
        repeat(3) { scene.render().close() }
        check(gapInkCount(gapWidth) == 0) { "Progress did not fade out with controls" }

        controlsAlpha = 1f
        width = 200
        repeat(3) { scene.render().close() }
        check(gapInkCount(200 - (3 * 48 + 8)) == 0) { "Progress did not hide at narrow width" }

        width = 320
        repeat(3) { scene.render().close() }
        check(gapInkBounds(gapWidth) != null) { "Progress did not reappear after widening" }

        player.clear()
        withTimeout(3000) { while (progress.media.value != null) delay(5) }
        check(texts(gapWidth).isEmpty() && gapInkCount(gapWidth) == 0) { "Progress remained after clearing track" }
        println("Player bar progress formatting, updates, click handling, fade, narrow hide and clear passed")
    } finally {
        gap.close()
        player.clear()
        withTimeout(3000) { while (progress.media.value != null) delay(5) }
        scene.close()
    }
}

@Suppress("UNCHECKED_CAST")
private suspend fun checkBarExpandedArtist() {
    val gap = PlayerBarGap.resolve(WorkshopApi::class.java)
    val timeSite = checkNotNull(gap.expandedTime) { "Expanded time text entry not resolved" }
    checkWorkshopSites(gap.site, after = listOf(timeSite))
    val progress = PlaybackProgress()
    val monitorType = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    val monitor = monitorType.getField("INSTANCE").get(null)
    val updateRemote = monitorType.methods.single { it.name.startsWith("updateRemotePlayback") }
    val remoteCtor = updateRemote.parameterTypes.single().constructors.single { it.parameterCount == 6 }
    val itemCtor = Class.forName("com.xuncorp.pisces.PiscesMediaItem").constructors.single()
    val progressType = remoteCtor.parameterTypes[1]
    val progressCtor = progressType.getConstructor(Long::class.java, Long::class.java)
    suspend fun emitTrack(id: String, title: String, artist: String, position: Long, duration: Long) {
        val item = itemCtor.newInstance(id, title, artist, "album", "path", "cover")
        val sample = progressCtor.newInstance(position, duration)
        updateRemote.invoke(monitor, remoteCtor.newInstance(item, sample, false, false, 1f, null))
        withTimeout(3000) {
            while (progress.media.value !== item || progress.read() != (position to duration)) delay(5)
        }
    }
    emitTrack("exp1", "安徒生不后悔", "许嵩", 4_000, 230_000)
    gap.showProgress = true
    val scene = ImageComposeScene(280, 64, Density(1f)) {
        Column(Modifier.fillMaxWidth()) {
            com.moriafly.salt.ui.Text("安徒生不后悔", maxLines = 1)
            Spacer(Modifier.height(2.dp))
            // Mirror SPW 1.21+ MiniPlayerTrackInfo's AnimatedContent slot wrapping MiniTimeText.
            Box(Modifier.fillMaxWidth()) {
                timeSite.method.invoke(null, Modifier, currentComposer, 0, 1)
                gap.ExpandedArtist()
            }
        }
    }
    fun referencePixels(title: String, line: @androidx.compose.runtime.Composable () -> Unit): List<Int> {
        val ref = ImageComposeScene(280, 64, Density(1f)) {
            Column(Modifier.fillMaxWidth()) {
                com.moriafly.salt.ui.Text(title, maxLines = 1)
                Spacer(Modifier.height(2.dp))
                line()
            }
        }
        return try {
            repeat(3) { ref.render().close() }
            ref.render().use { image ->
                Bitmap.makeFromImage(image).use { bmp ->
                    List(280 * 64) { i -> bmp.getColor(i % 280, i / 280) }
                }
            }
        } finally {
            ref.close()
        }
    }
    var time = 0L
    fun actualPixels(advanceMs: Long = 16): List<Int> {
        time += advanceMs
        return scene.render(time * 1_000_000).use { image ->
            Bitmap.makeFromImage(image).use { bmp ->
                List(280 * 64) { i -> bmp.getColor(i % 280, i / 280) }
            }
        }
    }
    fun artistRef(artist: String) = referencePixels("安徒生不后悔") {
        com.moriafly.salt.ui.Text(
            text = artist,
            color = com.moriafly.salt.ui.SaltTheme.colors.subText,
            style = com.moriafly.salt.ui.SaltTheme.textStyles.sub,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
    fun nativeRef() = referencePixels("安徒生不后悔") {
        timeSite.method.invoke(null, Modifier, currentComposer, 0, 1)
    }
    try {
        val xuSongRef = artistRef("许嵩")
        repeat(3) { actualPixels() }
        check(actualPixels() == xuSongRef) { "Expanded bar did not match artist pixels" }

        // Change both position AND duration (the exact trigger that leaked 00:0403:50).
        emitTrack("exp1", "安徒生不后悔", "许嵩", 5_000, 252_000)
        repeat(3) { actualPixels() }
        check(actualPixels() == xuSongRef) { "Time/duration leaked through on progress update" }

        gap.showProgress = false
        repeat(3) { actualPixels() }
        check(actualPixels() == nativeRef()) { "Native time text not restored when showProgress=false" }

        gap.showProgress = true
        emitTrack("exp2", "安徒生不后悔", "周杰伦", 12_000, 293_000)
        repeat(3) { actualPixels() }
        check(actualPixels() == artistRef("周杰伦")) { "Updated artist pixels did not match" }

        val longArtist = "All The Times (Mandarin Version) - A Very Long Artist Name"
        emitTrack("exp3", "安徒生不后悔", longArtist, 12_000, 293_000)
        repeat(3) { actualPixels() }
        val staticLong = actualPixels()
        check(actualPixels(2000) == staticLong) { "Long expanded artist scrolled while marquee was disabled" }

        gap.marquee = true
        repeat(3) { actualPixels() }
        val marqueeStart = actualPixels()
        check(actualPixels(500) == marqueeStart) { "Long expanded artist started scrolling before initial delay" }
        check(actualPixels(1500) != marqueeStart) { "Long expanded artist did not scroll when marquee was enabled" }

        gap.marquee = false
        repeat(3) { actualPixels() }
        check(actualPixels(2000) == staticLong) { "Long expanded artist did not stop when marquee was disabled" }

        gap.close()
        repeat(3) { actualPixels() }
        check(actualPixels() == nativeRef()) { "Native time text not restored on close" }
        println("Expanded player bar artist preservation, ticks, duration change, marquee, switch and restore passed (pixel-exact)")
    } finally {
        gap.close()
        loadTrack(null)
        scene.close()
    }
}

private suspend fun checkExpandedBarBothLinesMarquee() {
    val gap = PlayerBarGap.resolve(WorkshopApi::class.java)
    val timeSite = checkNotNull(gap.expandedTime) { "Expanded time text entry not resolved" }
    val text = PlayerBarText(PlayerBarTextMode.Marquee)
    val longTitle = "All The Times (Mandarin Version) - A Very Long Song Title"
    val longArtist = "All The Times (Mandarin Version) - A Very Long Artist Name"
    val scene = ImageComposeScene(280, 64, Density(1f)) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                Column(Modifier.fillMaxWidth()) {
                    com.moriafly.salt.ui.Text(longTitle, maxLines = 1)
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.fillMaxWidth()) {
                        Box {
                            timeSite.method.invoke(null, Modifier, currentComposer, 0, 1)
                            gap.ExpandedArtist()
                        }
                    }
                }
            }
            text.Decorate { 1f }
        }
    }
    var time = 0L
    fun renderSplit(advanceMs: Long = 16): Labels {
        time += advanceMs
        return scene.render(time * 1_000_000).use { image ->
            Bitmap.makeFromImage(image).use { bmp ->
                fun ink(ys: IntRange) = buildList {
                    for (y in ys) for (x in 0 until 280) {
                        if (bmp.getColor(x, y) ushr 24 > 30) add(y * 280 + x)
                    }
                }
                Labels(ink(0 until 24), ink(24 until 64))
            }
        }
    }
    try {
        gap.showProgress = true
        gap.marquee = true
        loadTrack(longTitle, longArtist, id = "both-long")
        repeat(3) { renderSplit() }
        val start = renderSplit()
        check(start.title.isNotEmpty() && start.artist.isNotEmpty())
        check(renderSplit(500) == start) { "Expanded title or artist scrolled before initial delay" }
        val moved = renderSplit(1500)
        check(moved.title != start.title) { "Expanded title did not scroll with animated Expand column" }
        check(moved.artist != start.artist) { "Expanded artist did not scroll with animated Expand column" }
        println("Expanded bar animated column title and artist simultaneous marquee passed")
    } finally {
        text.close()
        gap.close()
        loadTrack(null)
        scene.close()
    }
}

private fun checkBarGapSetting() {
    val menu = playerBarMenu(WorkshopApi::class.java)
    val timeText = playerBarExpandedTime(WorkshopApi::class.java)
    val hooks = TestUiRegistrar(setOf(menu), setOf(timeText))
    val settings = TestPluginSettings(hooks)
    WorkshopApi.instance = settings
    val plugin = EnhancementPlugin(PluginContext("test.gap", "1", ".", "1.20.0", Channel.Steam))
    plugin.start()
    try {
        check(hooks.registered.isEmpty())
        settings.change("player_bar_progress" to true)
        val installed = hooks.registered.getValue(menu)
        val installedTime = hooks.registered.getValue(timeText)
        check(settings.permissionChecks > 0)
        settings.change("player_bar_progress" to true, "player_bar_right_gap" to true)
        check(hooks.registered[menu] === installed && hooks.registered[timeText] === installedTime)
        settings.change("player_bar_right_gap" to true)
        check(hooks.registered[menu] === installed && hooks.registered[timeText] === installedTime)
        settings.change()
        check(hooks.registered.isEmpty())
        settings.change("player_bar_progress" to true)
        check(hooks.registered.keys == setOf(menu, timeText))
    } finally {
        plugin.stop()
    }
    check(hooks.registered.isEmpty())
}

private suspend fun checkMenu(navigation: TestNavigation, requests: List<String>, width: Int, density: Float) {
    val gap = PlayerBarGap.resolve(WorkshopApi::class.java)
    checkWorkshopSites(gap.site)
    val owner = menuViewModelOwner()
    val height = (56 * density).roundToInt()
    val scene = ImageComposeScene((width * density).roundToInt(), height, Density(density)) {
        CompositionLocalProvider(navigation.local provides navigation.navigator, owner) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                gap.TrailingContent(listOf({ 1f }, Modifier.weight(1f)))
            }
        }
    }
    suspend fun click(x: Float, button: PointerButton = PointerButton.Primary) {
        val point = Offset(x * density, height / 2f)
        val buttons = PointerButtons(
            isPrimaryPressed = button == PointerButton.Primary,
            isSecondaryPressed = button == PointerButton.Secondary
        )
        scene.sendPointerEvent(PointerEventType.Press, point, buttons = buttons, button = button)
        scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = button)
        yield()
    }
    fun targets(): List<Rect> {
        repeat(3) { scene.render().close() }
        return scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            .map { it.boundsInRoot }.sortedBy { it.left }
    }
    try {
        val enabled = targets()
        // The native group is three 48 dp buttons and an 8 dp end inset.
        val gapWidth = width - (3 * 48f + 8f)
        check(enabled.size == 4 && enabled.first() == Rect(0f, 0f, gapWidth * density, height.toFloat()))
        val before = requests.size
        if (before == 0) {
            click(gapWidth / 2)
            check(requests.isEmpty()) { "Opened without a track" }
            loadTrack()
        }
        click(width - 4f)
        click(gapWidth / 2, PointerButton.Secondary)
        check(requests.size == before)
        click(gapWidth / 2)
        check(requests.drop(before) == listOf("Expand"))
        gap.close()
        check(targets() == enabled.drop(1)) { "Button bounds changed" }
        click(gapWidth / 2)
        check(requests.size == before + 1)
        println("Native menu layout, playback navigation and disable passed at width $width dp, density $density")
    } finally {
        scene.close()
    }
}

// Provide the same scoped view model that SPW's desktop menu requests.
private fun menuViewModelOwner(): ProvidedValue<*> {
    val owner = Class.forName("androidx.lifecycle.ViewModelStoreOwner")
    val store = Class.forName("androidx.lifecycle.ViewModelStore").getConstructor().newInstance()
    val instance = Proxy.newProxyInstance(owner.classLoader, arrayOf(owner)) { proxy, method, args ->
        when (method.name) {
            "getViewModelStore" -> store
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            else -> "Test owner"
        }
    }
    val provider = with(DesktopUi(WorkshopApi::class.java, "player.mini")) {
        marked("desktopMiniPlayerViewModel").calls().single {
            it.type().equalsString("(Landroidx/compose/runtime/Composer;I)Landroidx/lifecycle/ViewModelStoreOwner;")
        }.target().declaringClass.methods.single { it.parameterTypes.toList() == listOf(owner) }
    }
    return provider.invoke(null, instance) as ProvidedValue<*>
}

// Supply an in-memory item to SPW's playback monitor in this test JVM only.
internal suspend fun loadTrack(title: String? = "test", artist: String = "test", id: String = "test") {
    val type = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    val monitor = type.getField("INSTANCE").get(null)
    val item = title?.let {
        Class.forName("com.xuncorp.pisces.PiscesMediaItem").constructors.single()
            .newInstance(id, it, artist, "test", "test", "test")
    }
    val state = type.getMethod("getMediaItem").invoke(monitor) as StateFlow<*>
    val progress = type.getMethod("getProgress").invoke(monitor) as StateFlow<*>
    val update = type.methods.single { it.name.startsWith("updateRemotePlayback") }
    val playback = item?.let { track ->
        update.parameterTypes.single().constructors.single { it.parameterCount == 6 }
            .newInstance(track, progress.value, false, false, 1f, null)
    }
    update.invoke(monitor, playback)
    withTimeout(3000) { state.first { it === item } }
}
