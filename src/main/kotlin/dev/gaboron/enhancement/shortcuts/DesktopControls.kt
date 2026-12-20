package dev.gaboron.enhancement.shortcuts

import com.xuncorp.spw.workshop.api.WorkshopApi

/** Resolve against SPW's own loader. Merely registering shortcuts must not start any host services. */
private fun hostClass(name: String) = WorkshopApi::class.java.classLoader.loadClass("com.xuncorp.voxzen.$name")

internal class PlaybackModes {
    private val controller = hostClass("service.PlaybackController")
    private val instance = controller.getField("INSTANCE")
    private val cycleMode = controller.getMethod("changePlaybackMode")
    private val change = controller.methods.single { it.name == "changePlaybackMode" && it.parameterCount == 1 }
    private val modes = change.parameterTypes.single().enumConstants.associateBy { (it as Enum<*>).name }

    fun cycle() {
        cycleMode.invoke(instance.get(null))
    }

    fun select(name: String): () -> Unit {
        val mode = modes.getValue(name)
        return { change.invoke(instance.get(null), mode) }
    }
}

internal class PlaybackSpeed {
    private val controller = hostClass("service.PlaybackController")
    private val instance = controller.getField("INSTANCE")
    private val read = controller.getMethod("getPlaybackSpeed")
    private val write = controller.getMethod("setPreferredSpeed", Float::class.java)

    fun get() = read.invoke(instance.get(null)) as Float

    fun set(speed: Float) {
        write.invoke(instance.get(null), speed)
    }
}

internal class WindowSettings {
    private val config = hostClass("util.AppConfig")
    private val instance = config.getField("INSTANCE")

    fun toggle(property: String): () -> Unit {
        val read = config.getMethod("get$property")
        val write = config.getMethod("set$property", Boolean::class.java)
        return {
            val settings = instance.get(null)
            write.invoke(settings, !(read.invoke(settings) as Boolean))
        }
    }
}

internal class PageNavigation {
    private val config = hostClass("util.AppConfig")
    private val instance = config.getField("INSTANCE")
    private val collapsePlayer = config.getMethod("collapsePlaybackScreen")
    private val route = hostClass("ui.navigation.ScreenRoute")
    private val navigate = config.getMethod("navigateTo", route)

    fun collapse() {
        collapsePlayer.invoke(instance.get(null))
    }

    fun open(screen: String): () -> Unit {
        val target = hostClass("ui.navigation.ScreenRoute\$$screen").asSubclass(route).getField("INSTANCE")
        return {
            // Changing the back stack alone leaves the full player covering the destination.
            collapse()
            navigate.invoke(instance.get(null), target.get(null))
        }
    }
}
