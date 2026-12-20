package dev.gaboron.enhancement

import org.pf4j.PluginClassLoader
import org.pf4j.PluginManager
import org.pf4j.PluginState
import org.pf4j.PluginStateEvent
import org.pf4j.PluginStateListener

// Workshop constructs SpwPlugin with a context and leaves PF4J's wrapper unset.
internal fun workshopPluginManager(): PluginManager {
    val loader = EnhancementPlugin::class.java.classLoader as PluginClassLoader
    val field = PluginClassLoader::class.java.getDeclaredField("pluginManager")
    check(field.trySetAccessible())
    return field.get(loader) as PluginManager
}

/** SPW also calls stop on normal exit. Only a subsequent disable should undo Windows integration. */
internal class PluginRemovalListener(
    private val pluginId: String,
    private val onDisable: () -> Unit
) : PluginStateListener {
    private var manager: PluginManager? = null

    fun subscribe(): PluginManager {
        manager?.let { return it }
        val plugins = workshopPluginManager()
        plugins.addPluginStateListener(this)
        manager = plugins
        return plugins
    }

    override fun pluginStateChanged(event: PluginStateEvent) {
        if (event.plugin.pluginId != pluginId) return
        // Enum switch tables may be loaded too late, after PF4J has closed the class loader.
        if (event.pluginState == PluginState.DISABLED) {
            onDisable()
        } else if (event.pluginState == PluginState.UNLOADED) {
            // PF4J iterates the listener list while holding the manager monitor.
            val plugins = manager ?: return
            Thread.startVirtualThread { plugins.removePluginStateListener(this) }
        }
    }
}
