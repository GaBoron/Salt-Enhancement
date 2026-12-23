package dev.gaboron.enhancement.windows

import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.ptr.IntByReference
import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.PluginRemovalListener
import java.nio.file.Files
import java.nio.file.Path

internal class WindowsStartup(
    private val context: PluginContext,
    private val shortcut: () -> ManagedShortcut = ::startupShortcut,
    private val player: () -> Path = ::currentPlayerExecutable,
    private val steam: () -> Path = ::steamExecutable,
    private val storeId: () -> String = ::packageAppId
) {
    private val removal = PluginRemovalListener(context.pluginId, ::revoke)
    private var active: ManagedShortcut? = null
    private var applied: Mode? = null

    private enum class Mode { Steam, Direct, Store }

    @Synchronized
    fun configure(enabled: Boolean, skipSteam: Boolean) {
        if (!enabled) return revoke()
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val mode = when (context.spwChannel) {
            Channel.Steam -> if (skipSteam) Mode.Direct else Mode.Steam
            Channel.MS -> Mode.Store
        }
        if (applied == mode) return
        runCatching {
            removal.subscribe()
            val link = active ?: shortcut().also { active = it }
            when (mode) {
                Mode.Steam -> link.install(steam(), "-applaunch 3009140")
                Mode.Direct -> link.install(player())
                Mode.Store -> {
                    val explorer = Path.of(System.getenv("WINDIR"), "explorer.exe")
                    link.install(explorer, "shell:AppsFolder\\${storeId()}")
                }
            }
            applied = mode
        }.onFailure { failed("设置", it) }
    }

    @Synchronized
    fun stop(updating: Boolean) {
        applied = null
        // Keep the link through normal exit and the temporary disable during an update.
        if (updating) active = null
    }

    @Synchronized
    fun revoke() {
        applied = null
        runCatching {
            active?.revoke()
            active = null
        }.onFailure { failed("移除", it) }
    }

    private fun failed(action: String, error: Throwable) {
        val message = "无法${action}开机自启动"
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, message, error)
        WorkshopApi.ui.toast("$message，请查看椒盐日志。", WorkshopApi.Ui.ToastType.Warning)
    }
}

private fun startupShortcut(): ManagedShortcut {
    val startup = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Startup)
    val local = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData)
    return ManagedShortcut(
        Path.of(startup, "$PLAYER_NAME (Salt Enhancement).lnk"),
        Path.of(local, "Salt Enhancement", "startup.bin")
    )
}

private fun steamExecutable(): Path {
    val path = Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, "Software\\Valve\\Steam", "SteamExe")
    val executable = Path.of(path)
    check(
        executable.isAbsolute &&
            executable.fileName.toString().equals("steam.exe", true) &&
            Files.isRegularFile(executable)
    ) { "未找到 Steam 客户端" }
    return executable
}

// Store updates replace the versioned installation directory. Activate the stable package application ID.
private fun packageAppId(): String {
    val id = CharArray(131)
    val getId = NativeLibrary.getInstance("kernel32").getFunction("GetCurrentApplicationUserModelId")
    check(getId.invokeInt(arrayOf(IntByReference(id.size), id)) == 0) { "无法读取微软商店应用 ID" }
    return Native.toString(id).also { check('!' in it) }
}
