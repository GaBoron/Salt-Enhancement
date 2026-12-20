@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.runtime.snapshots.Snapshot
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.util.concurrent.CopyOnWriteArrayList

internal suspend fun checkDeviceVolumeMemory() = withContext(Dispatchers.Main) {
    // Resolve the installed host methods, then redirect volume commands and storage.
    check(PlayerVolume().deviceId() == null)
    val host = VolumeHost
    val output = host.playerVolume()
    val notices = CopyOnWriteArrayList<String>()
    val config = VolumeConfig()
    fun start() = DeviceVolumeMemory(config, { notices.add(it) }, output)
    val a = "{0.0.0.00000000}.{a}"
    val b = "{0.0.0.00000000}.{b}"
    fun system(default: String?) {
        host.publish(
            host.device("follow_system", "System"),
            host.device(a, "USB Audio", default = default == a),
            host.device(b, "USB Audio", default = default == b)
        )
    }
    suspend fun expect(level: Float, restored: Boolean = false) {
        repeat(8) {
            Snapshot.sendApplyNotifications()
            yield()
        }
        check(host.volume == level) { "Expected $level, got ${host.volume}, notices: $notices" }
        if (restored) check(host.lastVolume == level && host.savedVolume == level)
    }

    host.audioOutputDeviceId = "follow_system"
    host.volume = .21f
    start().use {
        expect(.21f)
        system(a)
        expect(.21f)
        host.audioOutputDeviceId = b
        expect(.21f)
        host.volume = .75f
        expect(.75f)
        host.audioOutputDeviceId = a
        expect(.21f, restored = true)
        host.volume = 0f
        expect(0f)
        host.audioOutputDeviceId = "follow_system"
        expect(0f)
        system(b)
        expect(.75f, restored = true)
        system(null)
        host.volume = .45f
        expect(.45f)
        system(a)
        expect(0f, restored = true)
        withTimeout(3000) {
            while (config.saved.size != 2) delay(10)
        }
        check(config.saved.values.toSet() == setOf(0f, .75f))
        host.volume = .19f // close before the next notification
    }
    check(config.saved.values.toSet() == setOf(.19f, .75f))
    system(b)
    expect(.19f)

    host.publish()
    host.volume = .3f
    config.reload()
    start().use {
        expect(.3f)
        system(b)
        expect(.75f, restored = true)
        host.audioOutputDeviceId = a
        expect(.19f, restored = true)
        val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
        val update = monitor.methods.single { it.name.startsWith("updateRemotePlayback") }
        val remote = update.parameterTypes.single().constructors.single { it.parameterCount == 6 }
        val source = monitor.getField("INSTANCE").get(null)
        update.invoke(source, remote.newInstance(null, PlaybackProgress().updates.value, true, false, 1f, null))
        host.volume = 1f
        expect(1f)
        update.invoke(source, null)
        expect(.19f, restored = true)
        check(notices.isEmpty())

        // SPW queues a device change, but applies volume immediately.
        host.engineDeviceId = a
        host.audioOutputDeviceId = b
        expect(.19f)
        host.engineDeviceId = null
        withTimeout(3000) {
            while (host.volume != .75f) delay(10)
        }
        expect(.75f, restored = true)
        host.audioOutputDeviceId = a
        expect(.19f, restored = true)
        host.engineDeviceId = a
        host.audioOutputDeviceId = b
        expect(.19f)
        host.audioOutputDeviceId = a
        delay(100)
        expect(.19f)
        host.engineDeviceId = null

        config.writable = false
        host.volume = .32f
        host.audioOutputDeviceId = b
        expect(.75f, restored = true)
        withTimeout(3000) {
            while (notices.isEmpty()) delay(10)
        }
        check(notices.single().contains("保存失败"))
        host.audioOutputDeviceId = a
        expect(.32f, restored = true)
        config.writable = true
    }
    check(config.saved.values.toSet() == setOf(.32f, .75f))
    start().use {
        expect(.32f)
        host.engineDeviceId = a
        host.audioOutputDeviceId = b
        expect(.32f)
        host.volume = .4f
        host.engineDeviceId = null
        delay(100)
        expect(.4f)
        host.audioOutputDeviceId = a
        expect(.32f, restored = true)
        host.engineDeviceId = a
        host.audioOutputDeviceId = b
        expect(.32f)
    }
    host.engineDeviceId = null
    delay(100)
    expect(.32f)
    check(config.saved.values.toSet() == setOf(.32f, .4f))
    host.publish()
    println("Checked per-device volume, matching names, follow system, mute, remote playback, restart and save retry")
}

private class VolumeConfig : ConfigHelper {
    private var values = mutableMapOf<String, Float>()
    @Volatile var saved = emptyMap<String, Float>()
    @Volatile var writable = true

    @Suppress("UNCHECKED_CAST")
    override fun <T> get(key: String, defaultValue: T): T = values[key] as T? ?: defaultValue

    override fun set(key: String, value: Any) {
        check('.' !in key)
        values[key] = value as Float
    }

    override fun save(): Boolean {
        if (writable) saved = values.toMap()
        return writable
    }

    override fun reload(): Boolean {
        values = saved.toMutableMap()
        return true
    }

    override fun getConfigPath() = error("No file access")
}
