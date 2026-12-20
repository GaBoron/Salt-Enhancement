@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.library

import com.xuncorp.spw.workshop.api.*
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import dev.gaboron.enhancement.EnhancementPlugin
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.lang.reflect.Proxy
import java.util.function.Consumer

fun main() = runBlocking(Dispatchers.Main) {
    // Cancel the native worker in this test JVM before exercising SPW's real refresh entry point.
    // Its job still records the request, but the scan cannot open a library or visit user folders.
    val manager = resolveLibraryRefresh().declaringClass
    fun field(type: Class<*>) = manager.declaredFields.single { it.type == type }.apply { isAccessible = true }
    val scope = field(CoroutineScope::class.java).get(null) as CoroutineScope
    scope.cancel()
    check(!scope.isActive)
    val job = field(Job::class.java)
    @Suppress("UNCHECKED_CAST")
    val refreshing = field(MutableStateFlow::class.java).get(null) as MutableStateFlow<Boolean>
    val monitor = Class.forName("com.xuncorp.voxzen.util.StartupMonitor")
    val instance = monitor.getField("INSTANCE").get(null)
    fun loaded() = monitor.getMethod("onAppLoaded").invoke(instance)
    val host = RefreshHost()
    WorkshopApi.instance = host
    val plugin = EnhancementPlugin(PluginContext("test.refresh", "1", ".", "1.20.0", Channel.MS))
    suspend fun waitUntil(condition: () -> Boolean) = withTimeout(3000) {
        while (!condition()) delay(10)
    }

    plugin.start()
    check(host.permissionChecks == 0)
    host.change(true)
    host.change(true)
    check(host.notices.single().contains("允许写入曲库"))
    plugin.stop()
    host.granted = true
    plugin.start()
    host.change(false)
    host.change(true)
    loaded()
    delay(250)
    check(job.get(null) == null) { "Switching on while running must wait for the next startup" }
    plugin.stop()

    fun start() {
        monitor.getDeclaredField("endTime").apply { isAccessible = true }.setLong(null, 0L)
        monitor.getMethod("onAppStarted").invoke(instance)
        plugin.start()
    }
    start()
    plugin.update()
    loaded()
    delay(250)
    check(job.get(null) == null) { "A pending refresh survived a plugin update" }

    start()
    host.granted = false
    loaded()
    waitUntil { host.notices.size == 2 }
    check(job.get(null) == null && host.notices.last().contains("允许写入曲库"))
    plugin.stop()

    host.granted = true
    refreshing.value = true
    start()
    val before = host.permissionChecks
    loaded()
    waitUntil { host.permissionChecks > before }
    check(job.get(null) == null) { "A manual scan was interrupted" }
    plugin.stop()

    refreshing.value = false
    start()
    delay(250)
    check(job.get(null) == null) { "Refresh ran before SPW finished startup" }
    loaded()
    waitUntil { job.get(null) != null }
    val request = job.get(null) as Job
    check(request.isCancelled)
    host.change(true)
    plugin.stop()
    plugin.start()
    loaded()
    delay(250)
    check(job.get(null) === request && host.notices.size == 2) { "Reloading the plugin repeated the refresh" }
    plugin.stop()
    println("Checked native refresh dispatch, startup, permission changes, cancellation, active scan and reload")
}

private class RefreshHost : WorkshopApi {
    var granted = false
    var permissionChecks = 0
    val notices = mutableListOf<String>()
    private var listener: Consumer<ConfigHelper>? = null
    private var enabled: Boolean? = null

    fun change(value: Boolean) {
        enabled = value
        checkNotNull(listener).accept(config)
    }

    private val config = stub<ConfigHelper> { name, args ->
        when (name) {
            "get" -> if (args[0] == "refresh_library_on_startup") enabled ?: args[1] else args[1]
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
            "isPermissionGranted" -> {
                check(args.single() == PluginPermission.LIBRARY_WRITE)
                permissionChecks++
                granted
            }
            else -> error(name)
        }
    }
    override val ui = stub<WorkshopApi.Ui> { _, args -> notices.add(args.first() as String) }
    override val library get() = error("Unexpected library read")
    override val playback get() = error("Unexpected playback access")
    override val hookRegistrar get() = error("Unexpected Hook access")

    private inline fun <reified T> stub(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T
}
