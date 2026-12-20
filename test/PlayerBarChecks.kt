@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestNavigation
import dev.gaboron.enhancement.ui.checkWorkshopSites
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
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
        checkMenu(navigation, requests, width = 320, density = 1f)
        checkMenu(navigation, requests, width = 200, density = 1.25f)
        checkPlayerBarText(navigation, menuViewModelOwner(), scale = 1f)
        checkPlayerBarText(navigation, menuViewModelOwner(), scale = 1.25f)
        checkBarLyricsSetting()
    } finally {
        collector.cancel()
    }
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
