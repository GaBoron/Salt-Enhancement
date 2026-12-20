package dev.gaboron.enhancement.smtc

import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import org.pf4j.PluginClassLoader
import org.pf4j.PluginManager
import org.pf4j.PluginState
import org.pf4j.PluginStateEvent
import org.pf4j.PluginStateListener

/** A normal SPW shutdown keeps the identity. A switch-off, disable or delete restores the original. */
internal class SmtcFix(
    private val context: PluginContext,
    private val showNotice: () -> AutoCloseable = { RestartPrompt().apply { show() } },
    private val install: () -> ShellIdentityRegistration = { ShellIdentityRegistration.install() }
) : PluginStateListener {
    private val log = System.getLogger(javaClass.name)
    private var manager: PluginManager? = null
    // null means we haven't read this instance's saved configuration yet.
    private var requested: Boolean? = null
    private var registration: ShellIdentityRegistration? = null
    private var prompt: AutoCloseable? = null

    @Synchronized
    fun configure(enabled: Boolean) {
        if (requested == enabled) return
        if (!enabled) {
            revoke()
            requested = false
            return
        }
        val switchedOn = requested == false
        requested = true
        if (context.spwChannel != Channel.Steam || !System.getProperty("os.name").startsWith("Windows")) {
            warn("SMTC 修复仅适用于 Windows 上的 Steam 版椒盐。")
            return
        }
        val identity = try {
            val plugins = manager ?: subscribe()
            if (plugins.getPlugin("spw-smtc-fix")?.pluginState == PluginState.STARTED) {
                warn("请先停用 SPW SMTC Fix，再重新打开 SMTC 修复开关。")
                return
            }
            install()
        } catch (error: Exception) {
            return failed(error)
        } catch (error: LinkageError) {
            return failed(error)
        }
        registration = identity
        // Older versions may already have reverted the repair during update. Reapply it silently.
        if (switchedOn && identity.changedThisRun) {
            prompt = runCatching(showNotice).getOrElse { error ->
                log.log(System.Logger.Level.WARNING, "无法显示 SMTC 重启提示", error)
                warn("SMTC 修复已完成，请手动重启椒盐。")
                null
            }
        }
    }

    // Workshop constructs SpwPlugin with a context and leaves PF4J's wrapper unset.
    private fun subscribe(): PluginManager {
        val loader = javaClass.classLoader as PluginClassLoader
        val field = PluginClassLoader::class.java.getDeclaredField("pluginManager")
        check(field.trySetAccessible())
        val plugins = field.get(loader) as PluginManager
        plugins.addPluginStateListener(this)
        manager = plugins
        return plugins
    }

    override fun pluginStateChanged(event: PluginStateEvent) {
        if (event.plugin.pluginId != context.pluginId) return
        // Enum switch tables may be loaded too late, after PF4J has closed the class loader.
        if (event.pluginState == PluginState.DISABLED) {
            revoke()
        } else if (event.pluginState == PluginState.UNLOADED) {
            // PF4J iterates the listener list while holding the manager monitor.
            val plugins = manager ?: return
            Thread.startVirtualThread { plugins.removePluginStateListener(this) }
        }
    }

    @Synchronized
    fun stop(updating: Boolean) {
        requested = null
        dismiss()
        runCatching { registration?.close() }.onFailure {
            log.log(System.Logger.Level.WARNING, "无法释放 SMTC 修复锁", it)
        }
        // After update() SPW sends DISABLED to the outgoing instance before loading its replacement.
        // Release this instance's right to restore the shared journal during that handover.
        if (updating) registration = null
    }

    @Synchronized
    fun revoke() {
        requested = null
        dismiss()
        val identity = registration ?: return
        runCatching { identity.revoke() }
            .onSuccess { registration = null }
            .onFailure {
                log.log(System.Logger.Level.WARNING, "未能还原 SMTC 应用身份，已保留恢复记录", it)
                warn("未能完全还原 SMTC 设置。请保留备份并查看椒盐日志。")
            }
    }

    private fun dismiss() {
        runCatching { prompt?.close() }.onFailure {
            log.log(System.Logger.Level.WARNING, "无法关闭 SMTC 重启提示", it)
        }
        prompt = null
    }

    private fun failed(error: Throwable) {
        log.log(System.Logger.Level.WARNING, "无法启用 SMTC 修复", error)
        warn("SMTC 修复未完成。请检查开始菜单快捷方式是否可写，详情见椒盐日志。")
    }

    private fun warn(message: String) = WorkshopApi.ui.toast(message, WorkshopApi.Ui.ToastType.Warning)
}
