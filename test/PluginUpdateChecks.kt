@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.updates

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.*
import com.moriafly.salt.ui.SaltTheme
import com.xuncorp.spw.workshop.api.*
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.ui.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.pf4j.DefaultPluginDescriptor
import org.pf4j.DefaultPluginManager
import org.pf4j.PluginWrapper
import java.io.IOException
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Path

fun main(args: Array<String>) = runBlocking {
    checkChannels()
    checkReleases()
    checkVersions(Path.of(args.single()))
    checkDialog()
    checkCancellation()
    println("Store-only activation, GitHub redirects, packaged manifests, versions and SaltUI links passed")
}

private fun checkChannels() {
    val method = Class.forName(AppDialog.OWNER).declaredMethods.single { it.name == AppDialog.METHOD }
    val site = Site(method, AppDialog.CALLER)
    WorkshopUi.resolve(site)
    for (channel in listOf(Channel.Steam, Channel.MS)) {
        val registrar = TestUiRegistrar(emptySet(), setOf(site))
        val host = TestPluginSettings(registrar)
        WorkshopApi.instance = host
        val plugin = EnhancementPlugin(PluginContext("test.updates", "1", ".", "1.20.0", channel))
        plugin.start()
        check(registrar.registered.isEmpty())
        fun enable() {
            host.change("check_plugin_updates" to true)
            check(registrar.registered.isNotEmpty() == (channel == Channel.MS))
        }
        enable()
        val first = registrar.registered.toMap()
        enable()
        check(first == registrar.registered)
        host.change("check_plugin_updates" to false)
        check(registrar.registered.isEmpty())
        enable()
        plugin.update()
        check(registrar.registered.isEmpty())
        plugin.start()
        check(registrar.registered.isNotEmpty() == (channel == Channel.MS))
        plugin.stop()
        check(registrar.registered.isEmpty())
        if (channel == Channel.Steam) check(host.permissionChecks == 0)
    }
}

private suspend fun checkReleases() {
    val repo = checkNotNull(GitHubRepository.from("https://GitHub.com/example/old.git/"))
    for (url in listOf("github.com.invalid", "github.com@invalid.com", "gitlab.com", "github.com:8443")) {
        check(GitHubRepository.from("https://$url/org/name") == null)
    }
    check(GitHubRepository.from("https://github.com/org/..") == null)
    val requests = mutableListOf<String>()
    val release = repo.latestRelease {
        requests.add(it.toString())
        if (requests.size == 1) "https://github.com/example/new/releases/latest"
        else "/example/new/releases/tag/v2.1.0%2Bwin"
    }
    check(requests == listOf("https://github.com/example/old/releases/latest", "https://github.com/example/new/releases/latest"))
    check(release == Release("v2.1.0+win", URI.create("https://github.com/example/new/releases/tag/v2.1.0+win")))
    for (location in listOf(
        null, "https://invalid.com/example/old/releases/latest", "/example/old/releases",
        "/other/project/releases/tag/v1.0.0", "/login", "/example/old/releases/tag/nightly",
        "/example/old/releases/latest"
    )) {
        check(repo.latestRelease { location } == null)
    }
}

private suspend fun checkVersions(archive: Path) {
    val manager = DefaultPluginManager(archive.parent)
    fun plugin(path: Path, version: String, id: String = "dev.gaboron.enhancement"): PluginWrapper {
        val descriptor = DefaultPluginDescriptor(id, "", "", version, "*", "", "")
        return PluginWrapper(manager, descriptor, path, EnhancementPlugin::class.java.classLoader)
    }
    FileSystems.newFileSystem(archive).use { files ->
        val directory = files.getPath("/")
        val plugins = listOf(
            plugin(archive, "1.9.9"), plugin(directory, "v1.10.0-rc.2"), plugin(archive, "1.10.0"),
            plugin(directory, "V1.10.0+local"), plugin(archive, "2.0.0"), plugin(directory, "invalid"),
            plugin(archive, "0.1.0", "mismatch"), plugin(files.getPath("/missing"), "0.2.0")
        )
        var calls = 0
        val updates = findPluginUpdates(plugins) { repo ->
            calls++
            check(repo.slug == "GaBoron/Salt-Enhancement")
            repo.latestRelease { "/GaBoron/Salt-Enhancement/releases/tag/v1.10.0+win" }
        }
        check(calls == 1)
        check(updates.map { it.installed } == listOf("1.9.9", "v1.10.0-rc.2"))
        check(updates.all { it.name == "Salt Enhancement" })
        check(findPluginUpdates(plugins) { throw IOException("Offline") }.isEmpty())
    }
}

private fun checkDialog() {
    val pages = mutableListOf<String>()
    val browser = object : UriHandler {
        override fun openUri(uri: String) { pages.add(uri) }
    }
    val results = listOf("Alpha", "Beta").map { name ->
        PluginUpdate(name, "1.9.9", Release("v1.10.0", URI.create("https://github.com/example/$name/releases/tag/v1.10.0")))
    }
    var checks = 0
    val prompt = PluginUpdatePrompt({ error(it) }) {
        checks++
        results
    }
    val scene = ImageComposeScene(800, 600) {
        CompositionLocalProvider(LocalUriHandler provides browser) { SaltTheme { prompt.Dialog() } }
    }
    var frame = 0L
    fun settle() = repeat(15) { scene.render(frame++ * 32_000_000L).close() }
    fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
    fun SemanticsNode.texts() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    fun click(label: String, index: Int = 0) {
        val button = nodes().filter { label in it.texts() }.sortedBy { it.boundsInRoot.top }[index]
        check(button.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
    }
    try {
        settle()
        val labels = nodes().flatMap { it.texts() }
        check(labels.containsAll(listOf("2 个插件有更新", "Alpha", "Beta", "1.9.9 → v1.10.0"))) { labels }
        check(pages.isEmpty())
        click("查看发布页", 1)
        click("查看发布页")
        check(pages == results.reversed().map { it.release.page.toString() })
        click("关闭")
        check(nodes().flatMap { it.texts() }.isEmpty())
        check(checks == 1)
    } finally {
        prompt.close()
        scene.close()
    }
}

private fun checkCancellation() {
    var checking = false
    val prompt = PluginUpdatePrompt({ error(it) }) {
        checking = true
        try {
            awaitCancellation()
        } finally {
            checking = false
        }
    }
    val scene = ImageComposeScene(400, 300) { SaltTheme { prompt.Dialog() } }
    try {
        repeat(3) { scene.render().close() }
        check(checking)
        prompt.close()
        repeat(3) { scene.render().close() }
        check(!checking)
    } finally {
        prompt.close()
        scene.close()
    }
}
