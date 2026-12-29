@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.ui

import com.xuncorp.spw.workshop.api.*
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import java.lang.reflect.Proxy
import java.util.function.Consumer

// Exercise the plugin's actual listener and saved settings with an in-memory SPW config.
internal class TestPluginSettings(override val hookRegistrar: HookRegistrar) : WorkshopApi {
    var permissionChecks = 0
        private set
    var hookGranted = true
    val notices = mutableListOf<String>()
    private var listener: Consumer<ConfigHelper>? = null
    private var values = emptyMap<String, Boolean>()

    fun change(vararg preferences: Pair<String, Boolean>) {
        values = mapOf(*preferences)
        checkNotNull(listener).accept(config)
    }

    private inline fun <reified T> stub(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T

    private val config = stub<ConfigHelper> { name, args ->
        when (name) {
            "get" -> values[args[0] as String] ?: args[1]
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
                permissionChecks++
                hookGranted && args.single() == PluginPermission.CLASS_TRANSFORM
            }
            else -> error(name)
        }
    }
    override val ui = stub<WorkshopApi.Ui> { name, args ->
        check(name == "toast" && !hookGranted) { "Unexpected notice: ${args.firstOrNull()}" }
        notices.add(args.first() as String)
    }
    override val playback get() = error("Unexpected playback access")
    override val library get() = error("Unexpected library access")
}
