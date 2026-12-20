package dev.gaboron.enhancement.updates

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.pf4j.DefaultVersionManager
import org.pf4j.PluginWrapper
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Manifest
import java.util.zip.ZipFile

internal data class PluginUpdate(val name: String, val installed: String, val release: Release)

private data class LocalPlugin(val name: String, val version: String, val repository: GitHubRepository)

private const val MANIFEST = "classes/META-INF/MANIFEST.MF"
private val versions = DefaultVersionManager()
private val log = System.getLogger("dev.gaboron.enhancement.updates")

/** Read the registered plugin's own manifest, never a dependency or a leftover workshop download. */
private fun readManifest(path: Path): Manifest? {
    if (Files.isDirectory(path)) return Files.newInputStream(path.resolve(MANIFEST)).use(::Manifest)
    return ZipFile(path.toFile()).use { archive ->
        val entry = archive.getEntry(MANIFEST) ?: return null
        archive.getInputStream(entry).use(::Manifest)
    }
}

private fun registeredPlugin(plugin: PluginWrapper): LocalPlugin? {
    val attributes = readManifest(plugin.pluginPath)?.mainAttributes ?: return null
    if (attributes.getValue("Plugin-Id") != plugin.pluginId) return null
    val url = attributes.getValue("Plugin-Open-Source-Url") ?: return null
    val repository = GitHubRepository.from(url) ?: return null
    val name = attributes.getValue("Plugin-Name")?.takeIf { it.isNotBlank() } ?: plugin.pluginId
    return LocalPlugin(name, plugin.descriptor.version, repository)
}

// PF4J compares build metadata too. It does not affect SemVer precedence.
private fun String.versionNumber(): String = trim().removePrefix("v").removePrefix("V").substringBefore('+')

private inline fun <T> tryPlugin(source: String, block: () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    log.log(System.Logger.Level.DEBUG, "跳过插件更新检查 $source", failure)
    null
}

internal suspend fun findPluginUpdates(
    plugins: List<PluginWrapper>,
    latest: suspend (GitHubRepository) -> Release? = { it.latestRelease() }
): List<PluginUpdate> = withContext(Dispatchers.IO.limitedParallelism(3)) {
    val repositories = plugins.mapNotNull { plugin ->
        currentCoroutineContext().ensureActive()
        tryPlugin(plugin.pluginId) { registeredPlugin(plugin) }
    }.groupBy { it.repository.slug.lowercase() }

    repositories.map { (slug, local) ->
        async {
            val release = tryPlugin(slug) { latest(local.first().repository) } ?: return@async emptyList()
            local.mapNotNull { plugin ->
                val newer = tryPlugin(slug) {
                    versions.compareVersions(release.tag.versionNumber(), plugin.version.versionNumber()) > 0
                }
                if (newer == true) PluginUpdate(plugin.name, plugin.version, release) else null
            }
        }
    }.awaitAll().flatten().sortedBy { it.name.lowercase() }
}
