@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.shortcuts

import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import com.xuncorp.spw.workshop.api.WorkshopApi

internal class Shortcut(val id: String, val title: String, val run: () -> Unit)

/** SPW accepts new actions only on the thread running SpwPlugin.start(). */
internal class ExtraShortcuts(private val warn: (String) -> Unit) : AutoCloseable {
    private val log = System.getLogger(javaClass.name)
    private var requested = false
    @Volatile private var active: List<AutoCloseable>? = null

    fun configure(enabled: Boolean, starting: Boolean) {
        if (enabled == requested) return
        if (!enabled) return close()
        requested = true
        val manager = WorkshopApi.manager
        if (!manager.isPermissionGranted(PluginPermission.KEY_BINDINGS)) {
            warn(PERMISSION_NOTICE)
            return
        }
        if (!starting) {
            warn("请重新启用 Salt Enhancement，再到「设置 → 键盘快捷键」中绑定按键。")
            return
        }

        val handles = mutableListOf<AutoCloseable>()
        try {
            val bindings = manager.keyBindingManager
            for (action in shortcutActions(WorkshopApi.playback)) {
                handles += bindings.register(action.id, action.title, defaultShortcut = null, hasGlobal = true) {
                    // Ignore callbacks queued before disable, including across a stop/start cycle.
                    if (active === handles && manager.isPermissionGranted(PluginPermission.KEY_BINDINGS)) {
                        execute(action)
                    }
                }
            }
            active = handles
        } catch (error: PluginPermissionDeniedException) {
            warn(PERMISSION_NOTICE)
        } catch (error: Exception) {
            failed(error)
        } catch (error: LinkageError) {
            failed(error)
        } finally {
            if (active !== handles) release(handles)
        }
    }

    private fun execute(action: Shortcut) {
        try {
            action.run()
        } catch (error: Exception) {
            log.log(System.Logger.Level.WARNING, "快捷键执行失败：${action.id}", error)
            warn("无法执行「${action.title}」，请检查椒盐日志。")
        }
    }

    private fun failed(error: Throwable) {
        log.log(System.Logger.Level.WARNING, "无法注册快捷键", error)
        warn("无法注册更多快捷键，请检查插件与当前 SPW 版本是否兼容。")
    }

    override fun close() {
        requested = false
        val handles = active ?: return
        active = null
        release(handles)
    }

    private fun release(handles: List<AutoCloseable>) {
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                log.log(System.Logger.Level.WARNING, "无法注销快捷键", it)
            }
        }
    }

    private companion object {
        const val PERMISSION_NOTICE = "请为 Salt Enhancement 授予「允许注册快捷键」权限，再重新启用插件。"
    }
}
