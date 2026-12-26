@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import dev.gaboron.enhancement.spwhooks.SpwHooks
import androidx.compose.runtime.snapshotFlow
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.reflect.ParameterizedType
import java.util.Base64

internal class DeviceVolumeMemory(
    private val config: ConfigHelper,
    private val warn: (String) -> Unit,
    private val output: PlayerVolume = PlayerVolume()
) : AutoCloseable {
    private val log = System.getLogger(javaClass.name)
    private val scope = CoroutineScope(Dispatchers.Main)
    private var device: String? = null
    private var level = Float.NaN
    private val pending = mutableMapOf<String, Float>()
    private var writer: Job? = null
    private var writeFailed = false
    @Volatile private var closed = false

    init {
        scope.launch {
            try {
                output.changes.collect {
                    val saved = observe() ?: return@collect
                    // The engine doesn't publish a completion event for every switch.
                    // Give it time to open the device, but never raise volume long after a failed switch.
                    withTimeoutOrNull(2_000) {
                        while (!tryRestore(saved)) delay(25)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failed(failure)
            } catch (failure: LinkageError) {
                failed(failure)
            }
        }
    }

    private fun failed(failure: Throwable) {
        log.log(System.Logger.Level.WARNING, "无法记住输出设备音量", failure)
        if (!closed) warn("无法记住输出设备音量，请检查插件与当前 SPW 版本是否兼容。")
    }

    @Synchronized
    private fun observe(): Float? {
        if (closed) return null
        // Device list and Compose notifications can arrive in either order.
        // Always read the live selection and volume together, including after a restore.
        val id = output.deviceId()
        val volume = output.volume
        if (id == null || volume !in 0f..1f) {
            device = null
            return null
        }
        // The final slider change and the next selection may share a Compose frame.
        device?.let { if (volume != level) remember(it, volume) }
        if (id == device) return null

        device = id
        level = volume
        val saved = pending[id] ?: config.get(key(id), -1f)
        if (saved in 0f..1f) return saved.takeIf { it != volume }
        remember(id, volume)
        return null
    }

    @Synchronized
    private fun tryRestore(saved: Float): Boolean {
        val id = device ?: return true
        if (closed || output.deviceId() != id || output.volume != level) return true
        // SPW queues device changes but applies volume immediately. A quieter level
        // can be applied early, a louder one must wait until the old output is gone.
        if (saved > level && !output.isCurrent(id)) return false
        output.restore(saved)
        level = saved
        return true
    }

    // ConfigHelper interprets dots in Windows endpoint IDs as nested JSON paths.
    private fun key(id: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(id.encodeToByteArray())

    private fun remember(id: String, volume: Float) {
        level = volume
        pending[id] = volume
        writer?.cancel()
        writer = scope.launch(Dispatchers.IO) {
            delay(350)
            save()
        }
    }

    @Synchronized
    private fun save() {
        if (pending.isEmpty()) return
        val written = try {
            pending.forEach { (id, value) -> config.set(key(id), value) }
            config.save()
        } catch (error: Exception) {
            log.log(System.Logger.Level.WARNING, "无法保存输出设备音量", error)
            false
        }
        if (written) pending.clear()
        if (!written && !writeFailed && !closed) warn("输出设备音量保存失败，请检查插件配置目录是否可写。")
        writeFailed = !written
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        val id = device
        // A slider change can still be waiting for a snapshot notification at shutdown.
        if (id != null) runCatching {
            val volume = output.volume
            if (volume in 0f..1f && volume != level && id == output.deviceId()) pending[id] = volume
        }.onFailure { log.log(System.Logger.Level.WARNING, "无法读取退出时的音量", it) }
        save()
    }
}

/** Observe the same state as SPW's audio settings without requiring the popup Hook. */
internal class PlayerVolume(loader: ClassLoader = WorkshopApi::class.java.classLoader) {
    private val monitor = loader.loadClass("com.xuncorp.voxzen.service.PlaybackMonitor")
    private val source = monitor.getField("INSTANCE").get(null)
    private val outputs = monitor.getMethod("getOutputDevices")
    private val devices = outputs.invoke(source) as StateFlow<*>
    private val remote = monitor.methods.single { it.name.substringBefore('$') == "getRemotePlaybackState" }
        .invoke(source) as StateFlow<*>

    // SPW renames the members of Device(id, name, deviceName, enabled, default, input, flags).
    // The default flag has no public getter. Identify both fields by their constructor values.
    private val list = (outputs.genericReturnType as ParameterizedType).actualTypeArguments.single() as ParameterizedType
    private val type = list.actualTypeArguments.single() as Class<*>
    private val sample = type.constructors.single().newInstance("id", "", "", false, true, false, 0)
    private fun field(kind: Class<*>, value: Any) = type.declaredFields.single {
        it.type == kind && it.trySetAccessible() && it.get(sample) == value
    }
    private val id = field(String::class.java, "id")
    private val isDefault = field(Boolean::class.java, true)

    private val config = loader.loadClass("com.xuncorp.voxzen.util.AppConfig")
    private val settings = config.getField("INSTANCE").get(null)
    private val selected = config.getMethod("getAudioOutputDeviceId")
    private val read = config.getMethod("getVolume")
    private val update = config.getMethod("updateVolume", Float::class.java)
    private val controller = loader.loadClass(SpwHooks.CONTROLLER)
    // Reading the singleton before devices are ready would start SPW's playback service.
    private val player by lazy { controller.getField("INSTANCE").get(null) }
    private val current = controller.getMethod("getCurrentDeviceId")
    private val change = SpwHooks(loader).resolve(SpwHooks.CHANGE_VOLUME)
    private val store = loader.loadClass("com.xuncorp.voxzen.util.Spkv")
    private val encode = store.getMethod("encode", String::class.java, Float::class.java)

    val volume get() = read.invoke(settings) as Float
    val changes = merge(
        devices,
        remote.map { it != null }.distinctUntilChanged(),
        snapshotFlow { selected.invoke(settings) to volume }
    )

    fun deviceId(): String? {
        if (remote.value != null) return null
        val selection = selected.invoke(settings) as String
        // The monitor publishes only usable outputs plus the follow-system entry.
        val device = (devices.value as List<*>).singleOrNull {
            if (selection == FOLLOW_SYSTEM) isDefault.getBoolean(it) else id.get(it) == selection
        } ?: return null
        return (id.get(device) as String).takeIf { it.isNotBlank() && it != FOLLOW_SYSTEM }
    }

    fun isCurrent(deviceId: String): Boolean {
        val active = current.invoke(player)
        return active == deviceId || (active == FOLLOW_SYSTEM && selected.invoke(settings) == FOLLOW_SYSTEM)
    }

    fun restore(volume: Float) {
        // As with SPW's volume shortcut, keep the slider, engine and startup value in sync.
        update.invoke(settings, volume)
        change.invoke(player, volume)
        encode.invoke(store.getField("INSTANCE").get(null), "volume", volume)
    }

    private companion object {
        const val FOLLOW_SYSTEM = "follow_system"
    }
}
