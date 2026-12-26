package dev.gaboron.enhancement.player

import dev.gaboron.enhancement.spwhooks.SpwHooks
import com.xuncorp.spw.workshop.api.WorkshopApi
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.ParameterizedType

/** Share SPW's progress binding without starting any services when registering shortcuts. */
internal class PlaybackProgress {
    private val monitor = WorkshopApi::class.java.classLoader.loadClass("com.xuncorp.voxzen.service.PlaybackMonitor")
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
    val updates by lazy { progress.invoke(instance.get(null)) as StateFlow<*> }
    val media by lazy { observe("getMediaItem") }
    val state by lazy { observe("getPlayerState") }
    val playing by lazy { observe("isPlaying") }
    val remote by lazy { observe("getRemotePlaybackState") }

    fun read(current: Any? = updates.value): Pair<Long, Long> =
        (position.invoke(current) as Long) to (duration.invoke(current) as Long)

    private fun observe(name: String): StateFlow<*> {
        val getter = monitor.methods.single { it.name.substringBefore('$') == name && it.parameterCount == 0 }
        return getter.invoke(instance.get(null)) as StateFlow<*>
    }
}

internal class PlaybackSpeed {
    private val controller = WorkshopApi::class.java.classLoader.loadClass(SpwHooks.CONTROLLER)
    private val instance = controller.getField("INSTANCE")
    private val read = SpwHooks(controller.classLoader).resolve(SpwHooks.SPEED)
    private val write = controller.getMethod("setPreferredSpeed", Float::class.java)

    fun get() = read.invoke(instance.get(null)) as Float

    fun set(speed: Float) {
        write.invoke(instance.get(null), speed)
    }
}
