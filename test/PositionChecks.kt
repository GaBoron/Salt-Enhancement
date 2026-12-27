@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import com.xuncorp.spw.workshop.api.*
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import dev.gaboron.enhancement.EnhancementPlugin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

fun main() = runBlocking {
    val host = PositionHost()
    WorkshopApi.instance = host
    val plugin = EnhancementPlugin(PluginContext("test.position", "1", ".", "1.20.0", Channel.MS))
    val player = LocalPlayer()
    suspend fun waitFor(condition: () -> Boolean) = withTimeout(3000) {
        while (!condition()) delay(10)
    }
    suspend fun track(id: String, position: Long = 0, duration: Long = 90_000, playing: Boolean = false) {
        host.id = id
        player.publish(id, position, duration, playing)
        waitFor { player.current(id, position, duration) }
    }

    plugin.start()
    host.change(true)
    check(host.notices.single().contains("权限") && host.stateReads == 0)
    host.granted = true
    track("a", 23_456, playing = true)
    host.change(true)
    waitFor { host.position == 23_456L }
    player.progress(25_432, 90_000)
    waitFor { player.current("a", 25_432, 90_000) }
    plugin.stop()
    check(host.position == 25_432L) { "Lost the final position before the periodic save" }

    // A hot reload must not undo a manual rewind in this process.
    track("a")
    plugin.start()
    waitFor { host.position == 0L }
    check(host.seeks.isEmpty())
    player.progress(42_123, 90_000)
    waitFor { host.position == 42_123L }
    player.clear()
    delay(250)
    plugin.stop()
    check(host.position == 42_123L) { "Audio engine shutdown overwrote the bookmark" }

    host.newProcess()
    host.libraryReady = false
    plugin.start()
    track("a", duration = 0)
    waitFor { host.waitingForLibrary }
    check(host.seeks.isEmpty() && host.position == 42_123L)
    player.progress(0, 90_000)
    host.libraryReady = true
    waitFor { host.seeks.isNotEmpty() }
    host.change(true)
    player.progress(0, 90_001)
    delay(250)
    check(host.position == 42_123L)
    player.progress(19_000, 90_000)
    waitFor { host.position == 19_000L }
    track("b", 15_000)
    waitFor { host.position == 15_000L && host.saved["track_id"] == "b" }
    track("a")
    waitFor { host.position == 0L }
    check(host.seeks == listOf(42_123L))
    plugin.stop()

    suspend fun restart(id: String, position: Long, duration: Long = 90_000) {
        host.newProcess(mapOf("track_id" to "a", "position_ms" to 42_123L))
        track(id, position, duration)
        plugin.start()
        waitFor { host.position == position }
        check(host.seeks == listOf(42_123L))
    }
    restart("b", 0)
    plugin.stop()
    restart("a", 0, duration = 40_000)
    plugin.stop()
    restart("a", 7500)
    player.ended()
    waitFor { host.position == 0L }
    plugin.stop()

    restart("a", 12_000)
    host.change(false)
    check(host.position == 0L)
    track("a", 5000)
    delay(250)
    check(host.position == 0L && host.notices.size == 1 && host.seeks.size == 1)
    host.writable = false
    host.change(true)
    waitFor { host.notices.size == 2 }
    check(host.position == 0L && host.notices.last().contains("保存失败"))
    host.writable = true
    plugin.stop()
    check(host.position == 5000L) { "Failed saves must be retried on shutdown" }

    // A library that finishes loading after 2.5s must neither clear the saved bookmark nor give up on the track.
    host.newProcess(mapOf("track_id" to "a", "position_ms" to 42_123L))
    host.libraryReady = false
    host.waitingForLibrary = false
    track("a")
    plugin.start()
    waitFor { host.waitingForLibrary }
    delay(2800)
    check(host.saved["track_id"] == "a" && host.position == 42_123L && host.seeks.size == 1) {
        "Delayed library load must not clear the saved bookmark"
    }
    host.libraryReady = true
    waitFor { host.seeks.size == 2 }
    check(host.seeks.last() == 42_123L) { "Paused startup track must restore once the library becomes ready" }

    // After initial retries fail mid-session, keep the prior bookmark and retry on the same track once ready.
    host.libraryReady = false
    track("c", 12_000)
    delay(2800)
    check(host.saved["track_id"] == "a" && host.position == 42_123L) {
        "Unresolved track ID must not overwrite the existing bookmark"
    }
    host.libraryReady = true
    player.progress(14_000, 90_000)
    waitFor { host.saved["track_id"] == "c" && host.position == 14_000L }

    // Shutting down while the current track ID is unresolved must preserve the previous bookmark.
    host.libraryReady = false
    track("d", 8_000)
    delay(300)
    plugin.stop()
    check(host.saved["track_id"] == "c" && host.position == 14_000L) {
        "Shutdown during unresolved track lookup must keep the previous bookmark"
    }
    println("Checked SPW position saves, delayed startup, single seek, track changes, completion and lifecycle")
}

// Drive SPW's local StateFlows in this JVM without starting the audio engine or touching the library.
internal class LocalPlayer {
    private val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    private val source = monitor.getResourceAsStream("PlaybackMonitor.class")!!.use {
        val init = ClassFile.of().parse(it.readBytes()).methods().single { m -> m.methodName().equalsString("<clinit>") }
        val owner = init.code().get().elementList().filterIsInstance<InvokeInstruction>()
            .first { call -> call.owner().asInternalName().startsWith("com/xuncorp/pisces/") }.owner()
        Class.forName(owner.asInternalName().replace('/', '.'))
    }
    private fun type(name: String) =
        (monitor.getMethod(name).genericReturnType as ParameterizedType).actualTypeArguments.single() as Class<*>
    private fun set(type: Class<*>, value: Any?) {
        source.methods.single { it.parameterTypes.toList() == listOf(type) && it.returnType == Void.TYPE }
            .invoke(null, value)
    }
    private val item = type("getMediaItem")
    private val state = type("getPlayerState")
    private val time = type("getProgress")
    private val progress = PlaybackProgress()
    private val tracks = mutableMapOf<String, Any>()
    private fun state(name: String) = set(state, state.enumConstants.single { (it as Enum<*>).name == name })

    fun current(id: String, ms: Long, duration: Long) =
        progress.media.value == tracks[id] && progress.read() == (ms to duration)

    fun publish(id: String, ms: Long, duration: Long, playing: Boolean) {
        set(item, tracks.getOrPut(id) { item.constructors.single().newInstance(id, "", "", "", "", "") })
        progress(ms, duration)
        set(Boolean::class.java, playing)
        state("Ready")
    }

    fun progress(ms: Long, duration: Long) = set(time, time.constructors.single().newInstance(ms, duration))
    fun ended() = state("Ended")
    fun clear() {
        state("Idle")
        set(item, null)
        progress(0, 0)
    }
}

private class PositionHost : WorkshopApi {
    val notices = CopyOnWriteArrayList<String>()
    val seeks = CopyOnWriteArrayList<Long>()
    var granted = false
    var stateReads = 0
    @Volatile var libraryReady = true
    @Volatile var waitingForLibrary = false
    @Volatile var writable = true
    @Volatile var id = ""
    @Volatile var saved = emptyMap<String, Any>()
    val position get() = saved["position_ms"] as? Long
    private var listener: Consumer<ConfigHelper>? = null
    private var enabled = false
    private var pending = mutableMapOf<String, Any>()

    fun newProcess(values: Map<String, Any> = saved) {
        saved = values - "session"
        pending = saved.toMutableMap()
    }

    fun change(value: Boolean) {
        enabled = value
        checkNotNull(listener).accept(settings)
    }

    private val settings = stub<ConfigHelper> { name, args ->
        when (name) {
            "get" -> if (args[0] == "remember_playback_position") enabled else args[1]
            "reload" -> true
            else -> error(name)
        }
    }
    private val memory = stub<ConfigHelper> { name, args ->
        when (name) {
            "get" -> saved[args[0]] ?: args[1]
            "set" -> pending[args[0] as String] = args[1]!!
            "save" -> {
                if (writable) saved = pending.toMap()
                writable
            }
            else -> error(name)
        }
    }
    @Suppress("UNCHECKED_CAST")
    private val configs = stub<ConfigManager> { name, args ->
        when (name) {
            "getConfig" -> when (args.single()) {
                "enhancement.json" -> settings
                "playback-position.json" -> memory.also { stateReads++ }
                else -> error("Unexpected file")
            }
            "addConfigChangeListener" -> listener = args.last() as Consumer<ConfigHelper>
            "removeConfigChangeListener" -> listener = null
            else -> error(name)
        }
    }
    override val manager = stub<WorkshopApi.Manager> { name, args ->
        when (name) {
            "createConfigManager" -> configs
            "isPermissionGranted" -> granted && args.single() == PluginPermission.LIBRARY_READ
            else -> error(name)
        }
    }
    override val playback = stub<WorkshopApi.Playback> { name, args ->
        check(granted)
        when (name) {
            "getCurrentMediaItem" -> if (libraryReady) {
                MediaItem("same title", "", "", "", "", id = id)
            } else {
                waitingForLibrary = true
                null
            }
            "seekTo" -> seeks.add(args.single() as Long)
            else -> error(name)
        }
    }
    override val ui = stub<WorkshopApi.Ui> { _, args -> notices.add(args.first() as String) }
    override val library get() = error("Unexpected library access")
    override val hookRegistrar get() = error("Unexpected Hook access")

    private inline fun <reified T> stub(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T
}
