@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.ui

import io.github.gaboron.spwhooks.SpwHooks
import io.github.gaboron.spwhooks.DesktopHooks
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xuncorp.spw.workshop.api.WorkshopApi

/** Attach a single dismissible dialog to the host's main navigation surface. */
internal abstract class AppDialog : AutoCloseable {
    private var hook: AutoCloseable? = null
    private var closed by mutableStateOf(false)

    fun show() {
        hook = WorkshopApi.hookRegistrar.afterComposable(
            OWNER, METHOD, CALLER, parameterTypes = emptyList()
        ) { Dialog() }
    }

    @Composable
    fun Dialog() {
        if (!closed) Content()
    }

    @Composable
    protected abstract fun Content()

    @Synchronized
    override fun close() {
        closed = true
        val handle = hook ?: return
        hook = null
        runCatching { handle.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除弹窗", it)
        }
    }

    companion object {
        const val OWNER = SpwHooks.NAVIGATION
        val METHOD get() = SpwHooks(WorkshopApi::class.java.classLoader).resolve(DesktopHooks.NAVIGATION).target().name
        val CALLER: String by lazy {
            SpwHooks(WorkshopApi::class.java.classLoader).resolve(DesktopHooks.NAVIGATION).caller().name
        }
    }
}
