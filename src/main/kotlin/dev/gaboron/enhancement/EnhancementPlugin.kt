@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement

import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.SpwPlugin
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import dev.gaboron.enhancement.sidebar.CompactSidebar
import dev.gaboron.enhancement.sidebar.SidebarBindings
import dev.gaboron.enhancement.smtc.SmtcFix
import java.util.function.Consumer

class EnhancementPlugin(context: PluginContext) : SpwPlugin(context) {
    private var settings: ConfigManager? = null
    private var sidebar: CompactSidebar? = null
    private val smtc = SmtcFix(context)
    private val listener = Consumer<ConfigHelper> { if (it.reload()) applySettings(it) }

    @Synchronized
    override fun start() {
        if (settings != null) return
        val manager = WorkshopApi.manager.createConfigManager()
        settings = manager
        try {
            manager.addConfigChangeListener(CONFIG_FILE, listener)
            applySettings(manager.getConfig(CONFIG_FILE))
        } catch (failure: Throwable) {
            runCatching(::stop).onFailure(failure::addSuppressed)
            throw failure
        }
    }

    @Synchronized
    private fun applySettings(config: ConfigHelper) {
        if (settings == null) return
        smtc.configure(config.get("smtc_identity", false))
        configureSidebar(config.get("compact_sidebar", false))
    }

    private fun configureSidebar(enabled: Boolean) {
        if (enabled == (sidebar != null)) return
        if (!enabled) {
            removeSidebar()
            return
        }
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) {
            warn("请授予 Salt Enhancement 的 Hook 权限，然后重新启用插件。")
            return
        }
        try {
            val bindings = SidebarBindings.resolve(WorkshopApi::class.java)
            sidebar = CompactSidebar(bindings).also { it.install(WorkshopApi.hookRegistrar) }
        } catch (failure: Exception) {
            reportUnavailable(failure)
        } catch (failure: LinkageError) {
            reportUnavailable(failure)
        }
    }

    private fun reportUnavailable(error: Throwable) {
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法启用紧凑侧栏", error)
        warn("无法启用紧凑侧栏，请检查插件与当前 SPW 版本是否兼容。")
    }

    private fun warn(message: String) = WorkshopApi.ui.toast(message, WorkshopApi.Ui.ToastType.Warning)

    private fun removeSidebar() {
        val previous = sidebar
        sidebar = null
        previous?.close()
    }

    @Synchronized
    override fun stop() {
        val manager = settings ?: return
        settings = null
        try {
            manager.removeConfigChangeListener(listener)
        } finally {
            smtc.stop()
            removeSidebar()
        }
    }

    override fun update() = stop()
    override fun delete() {
        try {
            stop()
        } finally {
            smtc.revoke()
        }
    }

    private companion object {
        const val CONFIG_FILE = "enhancement.json"
    }
}
