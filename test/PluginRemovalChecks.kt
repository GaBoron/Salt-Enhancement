package dev.gaboron.enhancement.smtc

import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import org.pf4j.DefaultPluginDescriptor
import org.pf4j.DefaultPluginManager
import org.pf4j.PluginClassLoader
import org.pf4j.PluginState
import org.pf4j.PluginStateEvent
import org.pf4j.PluginWrapper
import java.nio.file.Files
import java.nio.file.Path

/** A healthy startup must still be able to undo a URL conversion after PF4J closes the loader. */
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
    for (disable in listOf(true, false)) {
        Files.writeString(url, original)
        ShellIdentityRegistration.install(host, state, listOf(programs)).close()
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
            fixture.javaClass.getMethod("resume", Path::class.java, Path::class.java, Path::class.java, String::class.java)
                .invoke(fixture, programs, state, host.executable, host.appId) as Runnable
        }
        check(Files.notExists(url))
        if (disable) plugins.disable(PluginWrapper(plugins, descriptor, root, loader)) else revoke.run()
        check(Files.readString(url) == original && Files.notExists(programs.resolve("Original.lnk")))
    }
    println("Disabled and deleted a resumed repair after PF4J loader close")
}

internal class PluginFixture {
    fun resume(programs: Path, state: Path, exe: Path, id: String): Runnable {
        val context = PluginContext("test.smtc", "1", ".", "1.20.0", Channel.Steam)
        var installs = 0
        val feature = SmtcFix(context) {
            installs++
            ShellIdentityRegistration.install(HostApplication(exe, exe, id), state, listOf(programs))
        }
        feature.configure(false)
        check(installs == 0)
        feature.configure(true)
        feature.configure(true)
        check(installs == 1)
        feature.stop()
        return Runnable { feature.revoke() }
    }
}
