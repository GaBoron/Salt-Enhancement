package dev.gaboron.enhancement.library

import io.github.gaboron.spwhooks.library.LibraryRefresh

import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.reflect.Method

internal class StartupLibraryRefresh(private val warn: (String) -> Unit) : AutoCloseable {
    private var enabled = false
    private var pending: Job? = null

    fun configure(requested: Boolean, starting: Boolean) {
        if (requested == enabled) return
        if (!requested) return close()
        enabled = true
        if (!canWrite() || !starting) return

        // Check the startup marker synchronously. A later plugin reload must not count as an app launch.
        pending = CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val loaded = LibraryRefresh.startupComplete()
                if (loaded()) return@launch

                // SPW sets the marker on the UI thread after loading the plugins and composing its main UI.
                val loadedInTime = withTimeoutOrNull(60_000) {
                    while (!loaded()) delay(100)
                }
                if (loadedInTime == null) {
                    warn("等待椒盐启动超时，请手动刷新音乐库。")
                    return@launch
                }
                val refresh = withContext(Dispatchers.Default) { resolveLibraryRefresh() }
                if (canWrite()) refreshIfIdle(refresh)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failed(failure)
            } catch (failure: LinkageError) {
                failed(failure)
            }
        }
    }

    private fun refreshIfIdle(refresh: Method) {
        val refreshing = LibraryRefresh.active(refresh)
        // Starting a second scan would cancel the host's current job.
        if (refreshing.value == false) refresh.invoke(null)
    }

    private fun canWrite(): Boolean {
        if (WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_WRITE)) return true
        warn("请为 Salt Enhancement 授予「允许写入曲库」权限，再重启椒盐以自动刷新音乐库。")
        return false
    }

    private fun failed(failure: Throwable) {
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法启动音乐库刷新", failure)
        warn("无法自动刷新音乐库，请手动刷新并检查插件与当前 SPW 版本是否兼容。")
    }

    override fun close() {
        enabled = false
        pending?.cancel()
        pending = null
    }
}


internal fun resolveLibraryRefresh(): Method = LibraryRefresh.resolve()
