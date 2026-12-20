package dev.gaboron.enhancement.cli

import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi.Ui.ToastType
import java.awt.EventQueue
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** SPW calls preference buttons as static methods, independently of config change events. */
internal object CliSetup {
    @Volatile private var active: PluginContext? = null
    private val busy = AtomicBoolean()

    fun start(context: PluginContext) {
        active = context
    }

    fun stop(context: PluginContext) {
        if (active === context) active = null
    }

    @JvmStatic fun install() = runClient("install")
    @JvmStatic fun status() = runClient("install-status")
    @JvmStatic fun uninstall() = runClient("uninstall")

    private fun runClient(action: String) {
        val context = active ?: return
        if (!busy.compareAndSet(false, true)) {
            WorkshopApi.ui.toast("命令行工具正在处理上一项操作，请稍后再试。", ToastType.Warning)
            return
        }
        Thread.ofPlatform().daemon().name("Salt Enhancement CLI setup").start {
            val result = runCatching { execute(context, action) }
            EventQueue.invokeLater {
                busy.set(false)
                if (active !== context) return@invokeLater
                result.fold(
                    onSuccess = { WorkshopApi.ui.toast(it, ToastType.Success) },
                    onFailure = { WorkshopApi.ui.toast(it.message ?: "无法管理命令行工具。", ToastType.Warning) }
                )
            }
        }
    }

    private fun execute(context: PluginContext, action: String): String {
        // PATH can point to a different program or an older version of this client.
        val executable = Path.of(context.pluginPath).resolve("spw.exe").toAbsolutePath()
        check(Files.isRegularFile(executable, LinkOption.NOFOLLOW_LINKS)) {
            "插件目录缺少 spw.exe，请重新导入完整的 Salt Enhancement 插件。"
        }
        val process = ProcessBuilder(executable.toString(), action).redirectErrorStream(true).start()
        try {
            check(process.waitFor(30, TimeUnit.SECONDS)) { "操作超时，请先查看命令行工具安装状态。" }
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
            check(output.isNotBlank()) { "命令行工具未返回结果，请重新导入插件。" }
            check(process.exitValue() == 0) { output }
            return output
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
