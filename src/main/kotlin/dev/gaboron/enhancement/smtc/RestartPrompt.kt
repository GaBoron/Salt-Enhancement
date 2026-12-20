@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.smtc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.moriafly.salt.ui.dialog.YesDialog
import com.xuncorp.spw.workshop.api.WorkshopApi

internal class RestartPrompt : AutoCloseable {
    private var hook: AutoCloseable? = null
    private var visible by mutableStateOf(true)

    fun show() {
        hook = WorkshopApi.hookRegistrar.afterComposable(
            OWNER, METHOD, CALLER, parameterTypes = emptyList()
        ) { Dialog() }
    }

    @Composable
    fun Dialog() {
        if (!visible) return
        YesDialog(
            onDismissRequest = ::close,
            title = "SMTC 修复已完成",
            content = "请完全退出椒盐，再从 Steam 打开，让 Windows 媒体控制重新读取应用名称和图标。",
            confirmText = "知道了"
        )
    }

    @Synchronized
    override fun close() {
        visible = false
        val handle = hook ?: return
        hook = null
        runCatching { handle.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除 SMTC 提示", it)
        }
    }

    companion object {
        const val OWNER = "com.xuncorp.voxzen.ui.navigation.AppNavigationKt"
        const val METHOD = "access\$Content"
        const val CALLER = "com.xuncorp.voxzen.ui.navigation.ComposableSingletons\$AppNavigationKt"
    }
}
