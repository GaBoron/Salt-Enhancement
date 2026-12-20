package dev.gaboron.enhancement.windows

import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.PluginRemovalListener
import dev.gaboron.enhancement.audio.AudioFormats
import java.nio.file.Path

internal class WindowsOpenWith(
    private val context: PluginContext,
    private val registration: () -> OpenWithRegistration = { OpenWithRegistration() },
    private val executable: () -> Path = ::currentPlayerExecutable
) {
    private val removal = PluginRemovalListener(context.pluginId, ::revoke)
    private var requested = emptySet<String>()
    private var active: OpenWithRegistration? = null

    @Synchronized
    fun configure(extensions: Set<String>) {
        if (extensions.isEmpty()) return revoke()
        if (extensions == requested) return
        requested = extensions
        if (context.spwChannel != Channel.Steam || !System.getProperty("os.name").startsWith("Windows")) {
            warn("此「打开方式」选项仅适用于 Windows 上的 Steam 版椒盐。")
            return
        }
        runCatching {
            removal.subscribe()
            val path = executable()
            // An earlier run may still own entries even if external edits now prevent an update.
            val current = active ?: registration().also { active = it }
            current.install(path, extensions)
        }.onFailure { failed("添加", it) }
    }

    @Synchronized
    fun stop(updating: Boolean) {
        requested = emptySet()
        // PF4J disables the outgoing instance during an update. The next instance takes over.
        if (updating) active = null
    }

    @Synchronized
    fun revoke() {
        requested = emptySet()
        val current = active ?: return
        runCatching {
            current.revoke()
            active = null
        }.onFailure { failed("撤回", it) }
    }

    private fun failed(action: String, error: Throwable) {
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法$action Windows 打开方式", error)
        warn("无法$action Windows「打开方式」中的椒盐入口，请查看椒盐日志。")
    }

    private fun warn(message: String) = WorkshopApi.ui.toast(message, WorkshopApi.Ui.ToastType.Warning)

    companion object {
        // CD tracks and optional DSD scanning aren't generally available. Windows cannot distinguish
        // audio-only MP4/M4S from video or partial downloads when offering an app by extension.
        private val music = setOf("aac", "aif", "aiff", "ape", "flac", "m4a", "mp3", "ogg", "opus", "wav", "wv")

        fun extensions(formats: AudioFormats?): Set<String> =
            music + (formats?.extensions.orEmpty() - AudioFormats.sharedContainers)
    }
}
