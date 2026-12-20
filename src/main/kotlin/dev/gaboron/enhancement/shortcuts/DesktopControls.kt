package dev.gaboron.enhancement.shortcuts

import com.xuncorp.spw.workshop.api.WorkshopApi
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.ParameterizedType

/** Resolve against SPW's own loader. Merely registering shortcuts must not start any host services. */
private fun hostClass(name: String) = WorkshopApi::class.java.classLoader.loadClass("com.xuncorp.voxzen.$name")

internal class PlaybackProgress {
    private val monitor = hostClass("service.PlaybackMonitor")
    private val instance = monitor.getField("INSTANCE")
    private val progress = monitor.getMethod("getProgress")
    private val type = (progress.genericReturnType as ParameterizedType).actualTypeArguments.single() as Class<*>

    // SPW renames both getters between builds. Probe the progress value (positionMs, durationMs)
    // with distinct constructor arguments instead of assuming an order for reflected methods.
    private val sample = type.getConstructor(Long::class.java, Long::class.java).newInstance(1L, 2L)
    private fun getter(value: Long) = type.declaredMethods.single {
        it.parameterCount == 0 && it.returnType == Long::class.java && it.invoke(sample) == value
    }
    private val position = getter(1L)
    private val duration = getter(2L)

    fun read(): Pair<Long, Long> {
        val current = (progress.invoke(instance.get(null)) as StateFlow<*>).value
        return (position.invoke(current) as Long) to (duration.invoke(current) as Long)
    }
}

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
