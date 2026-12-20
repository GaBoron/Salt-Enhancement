@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.smtc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.moriafly.salt.ui.dialog.YesDialog
import com.moriafly.salt.ui.dialog.YesNoDialog
import com.xuncorp.spw.workshop.api.WorkshopApi

internal class RestartPrompt(private val restart: () -> Unit = { relaunchAction().invoke() }) : AutoCloseable {
    private var hook: AutoCloseable? = null
    private var state by mutableStateOf(State.Ask)
    private enum class State { Ask, Restarting, Failed, Closed }

    fun show() {
        hook = WorkshopApi.hookRegistrar.afterComposable(
            OWNER, METHOD, CALLER, parameterTypes = emptyList()
        ) { Dialog() }
    }

    @Composable
    fun Dialog() {
        when (state) {
            State.Ask -> YesNoDialog(
                onDismissRequest = ::dismiss,
                onConfirm = ::confirm,
                title = "重启椒盐以应用修复？",
                content = "已修复 SMTC 应用名称和图标。重启后，Windows 媒体控制会重新读取这些信息。",
                cancelText = "稍后",
                confirmText = "立即重启"
            )
            State.Failed -> YesDialog(
                onDismissRequest = ::dismiss,
                title = "无法重启椒盐",
                content = "SMTC 修复已完成。请完全退出椒盐，再从 Steam 打开。",
                confirmText = "知道了"
            )
            else -> Unit
        }
    }

    @Synchronized
    fun dismiss() {
        state = State.Closed
    }

    fun confirm() {
        synchronized(this) {
            if (state != State.Ask) return
            state = State.Restarting
        }
        runCatching(restart).onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法重启椒盐", it)
            synchronized(this) {
                if (state == State.Restarting) state = State.Failed
            }
        }
    }

    override fun close() {
        dismiss()
        hook?.close()
        hook = null
    }

    companion object {
        const val OWNER = "com.xuncorp.voxzen.ui.navigation.AppNavigationKt"
        const val METHOD = "access\$Content"
        const val CALLER = "com.xuncorp.voxzen.ui.navigation.ComposableSingletons\$AppNavigationKt"

        // SPW starts its successor with --restart-from and waits for the original process to exit.
        fun relaunchAction(): () -> Unit {
            val type = WorkshopApi::class.java.classLoader.loadClass("com.xuncorp.voxzen.util.AppUtil")
            val instance = type.getField("INSTANCE").get(null)
            val method = type.getMethod("relaunchApp")
            return { method.invoke(instance) }
        }
    }
}
