@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.shortcuts

import com.xuncorp.spw.workshop.api.*
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import dev.gaboron.enhancement.EnhancementPlugin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.awt.event.KeyEvent
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Proxy
import java.util.function.Consumer

fun main() {
    checkPlaybackTargets()
    val host = TestHost()
    WorkshopApi.instance = host
    val plugin = EnhancementPlugin(PluginContext(PLUGIN_ID, "1", ".", "1.20.0", Channel.MS))
    plugin.start()
    check(host.keys.isEmpty() && host.notices.isEmpty())
    host.change(true)
    host.change(true)
    check(host.keys.isEmpty() && host.notices.size == 1) // Only start() can register.
    plugin.stop()

    host.granted = false
    plugin.start()
    check(host.keys.isEmpty() && host.notices.last().contains("权限"))
    plugin.stop()
    host.granted = true
    host.revokeAfter = 3
    plugin.start()
    check(!host.granted && host.keys.isEmpty()) { "Failed registration left active shortcuts" }
    plugin.stop()

    host.revokeAfter = null
    host.granted = true
    plugin.start()
    val registered = host.keys.toMap()
    check(registered.size == 29) { "Missing desktop actions: ${registered.keys}" }
    checkHostBindings(registered)
    plugin.start()
    host.change(true)
    check(host.keys == registered)
    val play = registered.getValue("play").handler
    play.run()
    registered.getValue("pause").handler.run()
    registered.getValue("seek-start").handler.run()
    check(host.calls == listOf("play", "pause", "seekTo(0)"))

    host.granted = false
    play.run()
    host.granted = true
    host.change(false)
    check(host.keys.isEmpty())
    play.run()
    host.change(true)
    check(host.keys.isEmpty())
    plugin.stop()
    plugin.start()
    check(host.keys.keys == registered.keys)
    play.run()
    check(host.calls.size == 3) { "Stale or unauthorized callback ran" }
    checkSeeking(host)
    plugin.update()
    check(host.keys.isEmpty())
    plugin.start()
    check(host.keys.size == registered.size)
    plugin.delete()
    check(host.keys.isEmpty())
    println("Checked ${registered.size} SPW shortcut actions, saved bindings, permissions and lifecycle")
}

// Feed synthetic progress to the installed monitor in this test JVM. No audio engine or network is started.
private fun checkSeeking(host: TestHost) {
    val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    val instance = monitor.getField("INSTANCE").get(null)
    val update = monitor.methods.single { it.name.startsWith("updateRemotePlayback") }
    val state = update.parameterTypes.single().constructors.single { it.parameterCount == 6 }
    val item = state.parameterTypes[0].constructors.single().newInstance("test", "", "", "", "", "")
    val progress = state.parameterTypes[1].getConstructor(Long::class.java, Long::class.java)
    val flow = monitor.getMethod("getProgress").invoke(instance) as StateFlow<*>
    fun at(ms: Long) {
        val value = progress.newInstance(ms, 90_000L)
        update.invoke(instance, state.newInstance(item, value, true, false, 1f, null))
        runBlocking { withTimeout(3000) { flow.first { it == value } } }
    }
    fun expect(id: String, destination: Long) {
        host.calls.clear()
        host.keys.getValue(id).handler.run()
        check(host.calls == listOf("seekTo($destination)")) { "$id: ${host.calls}" }
    }
    at(2500)
    expect("seek-back-30", 0)
    expect("seek-forward-30", 32_500)
    expect("previous-lyric", 1000)
    expect("current-lyric", 2000)
    expect("next-lyric", 3000)
    at(85_000)
    expect("seek-back-30", 55_000)
    expect("seek-forward-30", 90_000)
    update.invoke(instance, null)
}

private fun checkPlaybackTargets() {
    fun line(ms: Long, text: String = "line") = LyricsLine(ms, ms + 800, emptyList(), text, "")
    val lines = listOf(line(2000), line(1000), line(2000), line(2200, " "), line(3000), line(9000))
    fun jump(ms: Long, offset: Int) = lyricTarget(lines, ms, 5000, offset)
    check(jump(0, 1) == 1000L && jump(0, 0) == null)
    check(jump(1000, -1) == null && jump(2000, -1) == 1000L)
    check(jump(2400, 0) == 2000L && jump(2000, 1) == 3000L)
    check(jump(3100, 1) == null && lyricTarget(emptyList(), 0, 5000, 1) == null)
    val mixed = listOf(line(5000), line(4000), line(2000), line(0), line(3000), line(1000), line(2000))
    check(lyricTarget(mixed, 2000, 5000, -1) == 1000L)
    check(lyricTarget(mixed, 2000, 5000, 1) == 3000L)
    check(lyricTarget(mixed, 1000, 5000, -1) == 0L)
    check(lyricTarget(mixed, 4000, 5000, 1) == null)
    check(steppedSpeed(1.25f, 0.1f) == 1.35f && steppedSpeed(1.25f, -0.1f) == 1.15f)
    check(steppedSpeed(0.55f, -0.1f) == 0.5f && steppedSpeed(3.95f, 0.1f) == 4f)
}

private const val PLUGIN_ID = "test.shortcuts"
private class Key(val title: String, val default: ActionShortcut?, val global: Boolean, val handler: Runnable)

// Exercise SPW's own merge logic without reading or writing the user's shortcut preferences.
private fun checkHostBindings(keys: Map<String, Key>) {
    val host = Class.forName("com.xuncorp.voxzen.service.hotkey.WorkshopActionHotkeysKt")
    val resolve = host.methods.single { it.name == "resolveHotkeyBindings" }
    val parameter = resolve.genericParameterTypes[1] as ParameterizedType
    val descriptor = (parameter.actualTypeArguments.single() as Class<*>).constructors.single()
    val id = descriptor.parameterTypes.first().constructors.single()
    val actions = keys.map { (name, key) ->
        check(key.default == null && key.global)
        descriptor.newInstance(id.newInstance(PLUGIN_ID, name), key.title, key.default, key.global)
    }
    val binding = Class.forName("com.xuncorp.voxzen.data.model.HotkeyBinding").constructors.single { it.parameterCount == 3 }
    val shortcut = ActionShortcut(KeyEvent.VK_J, ActionShortcut.CONTROL)
    val modifiers = host.getMethod("hostModifiers", ActionShortcut::class.java).invoke(null, shortcut)
    val saved = listOf(binding.newInstance(id.newInstance(PLUGIN_ID, "speed-up"), shortcut.keyCode, modifiers))
    for (global in listOf(false, true)) {
        fun effective(stored: List<Any>, available: List<Any>) = resolve.invoke(null, stored, available, global) as List<*>
        check(effective(emptyList(), actions).isEmpty())
        check(effective(saved, actions) == saved)
        check(effective(saved, emptyList()).isEmpty())
    }
}

private class TestHost : WorkshopApi, KeyBindingManager {
    val keys = mutableMapOf<String, Key>()
    val notices = mutableListOf<String>()
    val calls = mutableListOf<String>()
    var granted = true
    var revokeAfter: Int? = null
    private var enabled: Boolean? = null
    private var listener: Consumer<ConfigHelper>? = null

    fun change(value: Boolean) {
        enabled = value
        checkNotNull(listener).accept(config)
    }

    private val config = stub<ConfigHelper> { name, args ->
        when (name) {
            "get" -> if (args[0] == "extra_shortcuts") enabled ?: args[1] else args[1]
            "reload" -> true
            else -> error(name)
        }
    }
    @Suppress("UNCHECKED_CAST")
    private val settings = stub<ConfigManager> { name, args ->
        when (name) {
            "getConfig" -> config
            "addConfigChangeListener" -> listener = args.last() as Consumer<ConfigHelper>
            "removeConfigChangeListener" -> listener = null
            else -> error(name)
        }
    }
    override val manager = stub<WorkshopApi.Manager> { name, args ->
        when (name) {
            "createConfigManager" -> settings
            "getKeyBindingManager" -> this
            "isPermissionGranted" -> granted && args.single() == PluginPermission.KEY_BINDINGS
            else -> error(name)
        }
    }
    override val ui = stub<WorkshopApi.Ui> { _, args -> notices.add(args.first() as String) }
    override val playback = stub<WorkshopApi.Playback> { name, args ->
        if (name == "getLyricsLines") {
            listOf(1000L, 2000L, 3000L).map { LyricsLine(it, it + 800, emptyList(), "line", "") }
        } else {
            calls.add(if (args.isEmpty()) name else "$name(${args.single()})")
        }
    }
    override val library get() = error("Unexpected library access")
    override val hookRegistrar get() = error("Unexpected Hook access")

    override fun register(
        actionId: String, title: String, defaultShortcut: ActionShortcut?, hasGlobal: Boolean, handler: Runnable
    ): AutoCloseable {
        if (keys.size == revokeAfter) {
            granted = false
            throw PluginPermissionDeniedException(PLUGIN_ID, PluginPermission.KEY_BINDINGS)
        }
        check(actionId.matches(Regex("[A-Za-z0-9_.-]{1,128}")) && title.isNotBlank() && title.length <= 128)
        check(keys.put(actionId, Key(title, defaultShortcut, hasGlobal, handler)) == null)
        return AutoCloseable { unregister(actionId) }
    }

    override fun unregister(actionId: String) {
        checkNotNull(keys.remove(actionId))
    }
}

private inline fun <reified T> stub(crossinline call: (String, Array<out Any?>) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        call(method.name, args ?: emptyArray())
    } as T
