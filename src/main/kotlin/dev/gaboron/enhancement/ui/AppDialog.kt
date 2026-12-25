@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.ui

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
        const val OWNER = "com.xuncorp.voxzen.ui.navigation.AppNavigationKt"
        const val METHOD = "AppNavigation"
        val CALLER: String by lazy {
            val targetOwner = OWNER.replace('.', '/')
            with(DesktopUi(WorkshopApi::class.java, "main")) {
                methods.single { method ->
                    method.owner() != targetOwner && method.calls().any {
                        it.owner().asInternalName() == targetOwner &&
                            it.name().equalsString(METHOD) &&
                            it.type().equalsString("(Landroidx/compose/runtime/Composer;I)V")
                    }
                }.owner().replace('/', '.')
            }
        }
    }
}
