package dev.gaboron.enhancement.cli

import com.sun.jna.platform.win32.Advapi32Util as Registry
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER as hkcu
import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import dev.gaboron.enhancement.EnhancementPlugin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.Desktop
import java.awt.EventQueue
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.BlockingQueue
import java.util.concurrent.TimeUnit

internal fun checkCliSetup(fixture: String, notices: BlockingQueue<String>) {
    val config = checkNotNull(CliSetup::class.java.getResourceAsStream("/preference_config.json"))
        .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
    val group = config.getValue("configs").jsonArray.single { it.jsonObject["title"]?.jsonPrimitive?.content == "命令行" }
    val preferences = group.jsonObject.getValue("preferences").jsonArray.map { it.jsonObject }
    check(preferences.single { it["key"]?.jsonPrimitive?.content == "cli_control" }["default_value"].toString() == "false")
    val buttons = preferences.filter { it.getValue("type").jsonPrimitive.content == "button" }.associate {
        val callback = it.getValue("on_click").jsonPrimitive.content
        it.getValue("title").jsonPrimitive.content to
            Class.forName(callback.substringBeforeLast('.')).getMethod(callback.substringAfterLast('.'))
    }
    fun click(title: String, expected: String) {
        EventQueue.invokeAndWait { buttons.getValue(title).invoke(null) }
        val result = notices.poll(10, TimeUnit.SECONDS)
        check(result != null && expected in result) { "$title expected $expected, received $result" }
    }

    val install = "安装或更新命令行工具"
    val status = "查看命令行工具安装状态"
    val uninstall = "卸载命令行工具"
    val root = Files.createTempDirectory("salt-cli-test-").toRealPath()
    val profile = "Software\\${root.fileName}"
    val env = "$profile\\Environment"
    check(!Registry.registryKeyExists(hkcu, profile))
    val plugin = EnhancementPlugin(PluginContext("test.setup", "1", root.toString(), "1.20.0", Channel.Steam))
    val source = root.resolve("spw.exe")
    val bin = root.resolve("Programs/Salt Enhancement/bin")
    val target = bin.resolve("spw.exe")
    fun path() = Registry.registryGetExpandableStringValue(hkcu, env, "Path")
    try {
        Registry.registryCreateKey(hkcu, profile)
        Registry.registryCreateKey(hkcu, env)
        val original = "%USERPROFILE%\\test-tools-${root.fileName};"
        Registry.registrySetExpandableStringValue(hkcu, env, "Path", original)
        plugin.start()
        click(status, "缺少 spw.exe")
        check(Path.of(fixture).fileName.toString() == "CliTestProfile.exe")
        Files.copy(Path.of(fixture), source)
        click(status, "未安装")
        click(install, "已添加到用户 PATH")
        check(path() == "$original$bin" && Files.mismatch(source, target) == -1L)
        click(install, "已是当前版本")
        check(path() == "$original$bin")
        Files.write(target, byteArrayOf(0), StandardOpenOption.APPEND)
        click(status, "可更新")
        click(install, "已更新")
        check(Files.mismatch(source, target) == -1L)
        click(uninstall, "已卸载")
        check(path() == original && !Files.exists(target))
        click(uninstall, "未安装")

        // Remove only our own entry even if another program has since extended PATH.
        click(install, "已添加到用户 PATH")
        val added = root.resolve("more tools")
        Registry.registrySetExpandableStringValue(hkcu, env, "Path", "$original$bin;$added")
        click(uninstall, "已卸载")
        check(path() == "$original$added")

        // A folder present before installation has no ownership record, even at the default location.
        Registry.registrySetStringValue(hkcu, env, "Path", bin.toString())
        click(install, "已安装")
        click(uninstall, "已卸载")
        check(Registry.registryGetStringValue(hkcu, env, "Path") == bin.toString())
        Registry.registryDeleteValue(hkcu, env, "Path")
        click(install, "已添加到用户 PATH")
        Files.writeString(bin.resolve("another.cmd"), "other")
        click(uninstall, "已卸载")
        check(path() == bin.toString() && !Files.exists(target))

        // The user already had a shared directory on PATH. Never claim or remove that entry.
        val shared = root.resolve(".local/bin")
        val sharedPath = original + shared.toString().replace('\\', '/') + "/"
        Registry.registrySetExpandableStringValue(hkcu, env, "Path", sharedPath)
        click(install, "已安装")
        check(Files.isRegularFile(shared.resolve("spw.exe")))
        click(uninstall, "已卸载")
        check(path() == sharedPath && !Files.exists(shared.resolve("spw.exe")))
        Files.writeString(shared.resolve("spw.cmd"), "other")
        click(install, "同名命令")
        Files.writeString(shared.resolve("spw.exe"), "unrelated")
        click(uninstall, "同名文件")
        check(path() == sharedPath && Files.readString(shared.resolve("spw.exe")) == "unrelated")
    } finally {
        plugin.stop()
        for (suffix in listOf("\\Software\\GaBoron\\Salt Enhancement", "\\Software\\GaBoron", "\\Software", "\\Environment", "")) {
            val key = profile + suffix
            if (Registry.registryKeyExists(hkcu, key)) Registry.registryDeleteKey(hkcu, key)
        }
        check(root == root.toRealPath() && Desktop.getDesktop().moveToTrash(root.toFile())) { root }
    }
    println("CLI preference buttons, install, update, uninstall, PATH preservation and conflict checks passed")
}
