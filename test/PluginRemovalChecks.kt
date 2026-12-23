package dev.gaboron.enhancement.smtc

import com.sun.jna.platform.win32.Advapi32Util as Registry
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import dev.gaboron.enhancement.windows.HostApplication
import dev.gaboron.enhancement.windows.ManagedShortcut
import dev.gaboron.enhancement.windows.OpenWithRegistration
import dev.gaboron.enhancement.windows.SendToShortcut
import dev.gaboron.enhancement.windows.WindowsOpenWith
import dev.gaboron.enhancement.windows.WindowsShellLink
import dev.gaboron.enhancement.windows.WindowsStartup
import org.pf4j.DefaultPluginDescriptor
import org.pf4j.DefaultPluginManager
import org.pf4j.PluginClassLoader
import org.pf4j.PluginState
import org.pf4j.PluginStateEvent
import org.pf4j.PluginWrapper
import java.nio.file.Files
import java.nio.file.Path

private enum class Removal { Disable, Delete, Update, UpgradeFromLegacy }

/** A plugin update includes a temporary disable. Only real removal should undo the URL conversion. */
internal fun checkPluginRemoval(root: Path, host: HostApplication) {
    val programs = Files.createDirectory(root.resolve("plugin-test"))
    val state = root.resolve("plugin-state")
    val url = programs.resolve("Original.url")
    val original = "[InternetShortcut]\r\nURL=steam://run/3009140\r\n"
    val descriptor = DefaultPluginDescriptor("test.smtc", "", "", "1.0.0", "*", "", "")
    val plugins = object : DefaultPluginManager(root) {
        fun disable(plugin: PluginWrapper) {
            plugin.pluginState = PluginState.DISABLED
            firePluginStateEvent(PluginStateEvent(this, plugin, PluginState.STOPPED))
        }
    }
    val extension = testExtension(host.appId)
    val key = "Software\\Classes\\.$extension"
    val candidates = "$key\\OpenWithProgids"
    val registration = OpenWithRegistration(host.appId)
    val sendTo = SendToShortcut(root.resolve("SendTo"), state)
    val startup = root.resolve("Startup/Player.lnk")
    val shortcut = root.resolve("SendTo/Salt Player for Windows.lnk")
    fun offered() = Registry.registryValueExists(HKEY_CURRENT_USER, candidates, host.appId)

    fun exercise(reason: Removal) {
        Files.writeString(url, original)
        if (reason != Removal.UpgradeFromLegacy) {
            ShellIdentityRegistration.install(host, state, listOf(programs)).close()
        }
        val journal = state.resolve("identity.properties")
        val applied = if (reason == Removal.Update) Files.readAllBytes(journal) else null
        val loader = object : PluginClassLoader(plugins, descriptor, SmtcFix::class.java.classLoader) {
            override fun loadClass(name: String): Class<*> {
                // Never fall back to the parent test JVM for unloaded plugin classes.
                if (name.startsWith("dev.gaboron.enhancement.")) return findLoadedClass(name) ?: findClass(name)
                return super.loadClass(name)
            }
        }
        val revoke = loader.use {
            it.addURL(SmtcFix::class.java.protectionDomain.codeSource.location)
            it.addURL(PluginFixture::class.java.protectionDomain.codeSource.location)
            val fixture = it.loadClass(PluginFixture::class.java.name).getConstructor().newInstance()
            fixture.javaClass.getMethod(
                "resume", Path::class.java, Path::class.java, Path::class.java, String::class.java, String::class.java
            ).invoke(fixture, programs, state, host.executable, host.appId, reason.name) as Runnable
        }
        check(Files.notExists(url))
        check(offered() && Files.isRegularFile(shortcut)) { "Normal exit must keep both file opening entries" }
        check(Files.isRegularFile(startup))
        if (reason == Removal.Delete) revoke.run() else plugins.disable(PluginWrapper(plugins, descriptor, root, loader))
        check(Files.exists(startup) == (reason == Removal.Update))
        if (applied != null) {
            check(Files.notExists(url) && applied.contentEquals(Files.readAllBytes(journal))) {
                "An update must keep the original backup and the active shortcut"
            }
            ShellIdentityRegistration.install(host, state, listOf(programs)).use {
                check(!it.changedThisRun)
                it.revoke()
            }
        }
        check(Files.readString(url) == original && Files.notExists(programs.resolve("Original.lnk")))
    }

    check(!Registry.registryKeyExists(HKEY_CURRENT_USER, key))
    try {
        for (reason in Removal.entries) {
            registration.install(host.executable, setOf(extension))
            if (reason != Removal.UpgradeFromLegacy) sendTo.install(host.executable)
            exercise(reason)
            check(offered() == (reason == Removal.Update))
            check(Files.exists(shortcut) == (reason == Removal.Update))
            sendTo.revoke()
            registration.revoke()
        }
    } finally {
        registration.revoke()
        for (path in listOf(candidates, key)) {
            if (Registry.registryKeyExists(HKEY_CURRENT_USER, path)) Registry.registryDeleteKey(HKEY_CURRENT_USER, path)
        }
    }
    println("PF4J disable/delete restore Windows integration and updates preserve it")
}

private fun testExtension(id: String) = "spw" + id.substringAfterLast('-')

internal class PluginFixture {
    fun resume(programs: Path, state: Path, exe: Path, id: String, scenario: String): Runnable {
        val reason = Removal.valueOf(scenario)
        val context = PluginContext("test.smtc", "1", ".", "1.20.0", Channel.Steam)
        val link = state.parent.resolve("Startup/Player.lnk")
        fun shortcut() = ManagedShortcut(link, state.resolve("startup.bin"))
        fun destination() = WindowsShellLink().use { it.readDestination(link) }
        val startup = WindowsStartup(context, ::shortcut, { exe }, { exe.resolveSibling("javaw.exe") })
        startup.configure(false, true)
        if (reason == Removal.Disable) {
            check(Files.notExists(link))
            val store = WindowsStartup(
                PluginContext("test.smtc", "1", ".", "1.20.0", Channel.MS),
                ::shortcut,
                storeId = { "TestPackage!Player" }
            )
            store.configure(true, true)
            check(destination().arguments == """shell:AppsFolder\TestPackage!Player""")
            store.configure(false, false)
            check(Files.notExists(link))
        }
        startup.configure(true, false)
        check(Path.of(destination().target) == exe.resolveSibling("javaw.exe"))
        check(destination().arguments == "-applaunch 3009140")
        startup.configure(true, true)
        check(Path.of(destination().target) == exe && destination().arguments.isEmpty())
        startup.configure(true, false)
        check(destination().arguments == "-applaunch 3009140")
        startup.configure(false, true)
        check(Files.notExists(link))
        startup.configure(true, true)
        val sendTo = state.parent.resolve("SendTo")
        val openWith = WindowsOpenWith(context, { OpenWithRegistration(id) }, { exe }, { SendToShortcut(sendTo, state) })
        val formats = setOf(testExtension(id))
        openWith.configure(formats)
        if (reason == Removal.UpgradeFromLegacy) {
            openWith.configure(emptySet())
            check(Files.notExists(sendTo.resolve("Salt Player for Windows.lnk")))
            check(!Registry.registryKeyExists(HKEY_CURRENT_USER, "Software\\Classes\\$id"))
            openWith.configure(formats)
        }
        var installs = 0
        var notices = 0
        var dismissed = 0
        val feature = SmtcFix(context, showNotice = {
            notices++
            AutoCloseable { dismissed++ }
        }) {
            installs++
            ShellIdentityRegistration.install(HostApplication(exe, exe, id), state, listOf(programs))
        }
        feature.configure(true)
        feature.configure(true)
        check(installs == 1 && notices == 0) { "Loading a saved setting must be silent even after a legacy rollback" }
        if (reason == Removal.UpgradeFromLegacy) {
            feature.configure(false)
            feature.configure(false)
            check(installs == 1 && Files.exists(programs.resolve("Original.url")))
            feature.configure(true)
            feature.configure(true)
            check(installs == 2 && notices == 1) { "Only a user switch-on should show the notice" }
        }
        startup.stop(updating = reason == Removal.Update)
        openWith.stop(updating = reason == Removal.Update)
        feature.stop(updating = reason == Removal.Update)
        check(dismissed == notices)
        // PF4J can still stop this instance during the following disable.
        if (reason == Removal.Update) {
            feature.stop(updating = false)
            openWith.stop(updating = false)
        }
        return Runnable {
            startup.revoke()
            openWith.revoke()
            feature.revoke()
        }
    }
}
