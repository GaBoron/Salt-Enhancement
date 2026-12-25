@file:OptIn(
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.popup.PopupMenu
import com.moriafly.salt.ui.popup.PopupState
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import kotlinx.coroutines.flow.StateFlow
import java.lang.classfile.ClassFile
import java.lang.classfile.Opcode
import java.lang.classfile.instruction.FieldInstruction
import java.lang.reflect.ParameterizedType

internal class ShuffleQueue : AutoCloseable {
    private val desktop = DesktopUi(WorkshopApi::class.java, "player.queue")
    val site = Site(
        with(desktop) { marked("PlaybackQueuePopup").target() },
        with(DesktopUi(WorkshopApi::class.java, "player.mini")) { marked("QueueControl").target().declaringClass.name }
    )
    private val position = with(desktop) {
        marked("PlaybackQueuePopup").calls().singleOrNull {
            it.type().stringValue().endsWith(")Landroidx/compose/ui/window/PopupPositionProvider;")
        }?.target()
    }
    private val nativeContent = with(desktop) { marked("PlaybackQueuePopupContent").target() }
    private val row = with(desktop) { marked("PlaybackQueueItem").target() }
    private val clear = with(desktop) {
        methods.single { method -> method.calls().any { it.name().equalsString("clearPlaybackQueue") } }.target()
    }
    private val controller = WorkshopApi::class.java.classLoader.loadClass("com.xuncorp.voxzen.service.PlaybackController")
    private val getQueue = controller.getMethod("getPlaybackQueueState")
    private val play = controller.getMethod("playMusicAt", Int::class.java, Boolean::class.java)
    private val player by lazy { controller.getField("INSTANCE").get(null) }
    private val queue by lazy { getQueue.invoke(player) as StateFlow<*> }
    val order = ShuffleOrder(getQueue.genericReturnType as ParameterizedType)
    private var handle: AutoCloseable? = null
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar) {
        handle = registrar.replaceComposable(
            site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
        ) { Content(it.arguments[0] as PopupState) }
    }

    @Composable
    private fun Content(popup: PopupState) {
        val provider = position?.invoke(null, currentComposer) as? PopupPositionProvider
        PopupMenu(popup.expend, popup::dismiss, popupPositionProvider = provider, scrollable = false) {
            val view = if (active) order.read(queue.collectAsState().value) else null
            if (view == null) {
                nativeContent.invoke(null, popup, currentComposer, 0)
            } else {
                Panel(view, { clear.invoke(null, popup) }) { index, entry ->
                    if (active) order.position(queue.value, index, entry)?.let { play.invoke(player, it, true) }
                }
            }
        }
    }

    @Composable
    internal fun Panel(view: ShuffleOrder.View, clearQueue: () -> Unit, select: (Int, Any?) -> Unit) {
        val height = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.67f).toDp() }
        Column(Modifier.width(360.dp).height(height.coerceIn(450.dp, 750.dp))) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("随机播放  ${view.index + 1}/${view.entries.size}", Modifier.weight(1f))
                Text("清空", Modifier.clickable(onClick = clearQueue).padding(8.dp))
            }
            Songs(view, select)
        }
    }

    @Composable
    private fun Songs(view: ShuffleOrder.View, select: (Int, Any?) -> Unit) {
        val scroll = rememberLazyListState(view.index)
        val current = order.id(view.entries[view.index])
        LaunchedEffect(current) {
            if (scroll.layoutInfo.visibleItemsInfo.none { it.key == current }) scroll.scrollToItem(view.index)
        }
        // Native drag callbacks always move normal-queue indices. Keep the native
        // row (including removal and playing indicator) without its drag wrapper.
        LazyColumn(Modifier.fillMaxSize(), state = scroll) {
            items(view.entries.size, key = { order.id(view.entries[it]) }) { index ->
                val entry = view.entries[index]
                val click = { select(index, entry) }
                row.invoke(null, click, order.media(entry), Modifier, currentComposer, 0, 0)
            }
        }
    }

    override fun close() {
        active = false
        runCatching { handle?.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除随机播放列表 Hook", it)
        }
        handle = null
    }
}

internal class ShuffleOrder(flow: ParameterizedType) {
    class View(val entries: List<*>, val index: Int)

    val state = (flow.actualTypeArguments.single() as ParameterizedType).rawType as Class<*>
    // SPW obfuscates both pairs of getters. Read the constructor's assignments
    // in parameter order, independent of field names and reflection ordering.
    private val fields = state.getResourceAsStream("/" + state.name.replace('.', '/') + ".class")!!.use { stream ->
        ClassFile.of().parse(stream.readBytes()).methods().single { it.methodName().equalsString("<init>") }
            .code().get().filterIsInstance<FieldInstruction>().filter { it.opcode() == Opcode.PUTFIELD }
            .map { state.getDeclaredField(it.name().stringValue()).apply { check(trySetAccessible()) } }
    }
    private val random = fields[0].type.enumConstants.single { (it as Enum<*>).name == "Random" }
    val item = ((fields[3].genericType as ParameterizedType).actualTypeArguments.single() as ParameterizedType)
        .rawType as Class<*>
    private val key = item.declaredMethods.single { it.parameterCount == 0 && it.returnType == Int::class.java && it.name != "hashCode" }
    private val value = item.declaredMethods.single { it.parameterCount == 0 && it.returnType == Any::class.java }

    init {
        check(fields.map { it.type } == listOf(random.javaClass, List::class.java, Int::class.java,
            List::class.java, Int::class.java, Boolean::class.java))
    }

    fun id(entry: Any?) = key.invoke(entry) as Int
    fun media(entry: Any?) = value.invoke(entry)

    fun read(snapshot: Any?): View? {
        if (snapshot == null || fields[0].get(snapshot) !== random) return null
        val entries = fields[3].get(snapshot) as List<*>
        val index = fields[4].getInt(snapshot)
        return if (index in entries.indices) View(entries, index) else null
    }

    // The queue can change between drawing the row and handling the click.
    fun position(snapshot: Any?, index: Int, entry: Any?): Int? {
        val entries = read(snapshot)?.entries ?: return null
        val wanted = id(entry)
        if (index in entries.indices && id(entries[index]) == wanted) return index
        return entries.indexOfFirst { id(it) == wanted }.takeIf { it >= 0 }
    }
}
