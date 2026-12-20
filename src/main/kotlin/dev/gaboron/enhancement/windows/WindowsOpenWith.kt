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
    private val executable: () -> Path = ::currentPlayerExecutable,
    private val shortcut: () -> SendToShortcut = { SendToShortcut.current() }
) {
    private val removal = PluginRemovalListener(context.pluginId, ::revoke)
    private var requested = emptySet<String>()
    private var active: OpenWithRegistration? = null
    private var sendTo: SendToShortcut? = null

    @Synchronized
    fun configure(extensions: Set<String>) {
        if (extensions.isEmpty()) return revoke()
        if (extensions == requested) return
        requested = extensions
        if (context.spwChannel != Channel.Steam || !System.getProperty("os.name").startsWith("Windows")) {
            warn("此「打开方式」选项仅适用于 Windows 上的 Steam 版椒盐。")
            return
        }
        val path = runCatching {
            removal.subscribe()
            executable()
        }.getOrElse { return failed("添加", "打开方式和发送到", it) }
        runCatching {
            // An earlier run may still own entries even if external edits now prevent an update.
            val current = active ?: registration().also { active = it }
            current.install(path, extensions)
        }.onFailure { failed("添加", "打开方式", it) }
        runCatching {
            val current = sendTo ?: shortcut().also { sendTo = it }
            current.install(path)
        }.onFailure { failed("添加", "发送到", it) }
    }

    @Synchronized
    fun stop(updating: Boolean) {
        requested = emptySet()
        // PF4J disables the outgoing instance during an update. The next instance takes over.
        if (updating) {
            active = null
            sendTo = null
        }
    }

    @Synchronized
    fun revoke() {
        requested = emptySet()
        runCatching {
            sendTo?.revoke()
            sendTo = null
        }.onFailure { failed("撤回", "发送到", it) }
        runCatching {
            active?.revoke()
            active = null
        }.onFailure { failed("撤回", "打开方式", it) }
    }

    private fun failed(action: String, menu: String, error: Throwable) {
        val message = "无法$action Windows「$menu」中的椒盐入口"
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, message, error)
        warn("$message，请查看椒盐日志。")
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
