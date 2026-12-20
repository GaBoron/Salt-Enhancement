package dev.gaboron.enhancement.updates

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.HttpURLConnection
import java.net.URI

internal data class Release(val tag: String, val page: URI)

internal class GitHubRepository private constructor(val slug: String) {
    /** GitHub can move a repository before redirecting /releases/latest to the actual tag. */
    suspend fun latestRelease(redirect: (URI) -> String? = ::requestRedirect): Release? {
        var current = slug
        repeat(4) {
            currentCoroutineContext().ensureActive()
            val endpoint = URI.create("https://github.com/$current/releases/latest")
            val location = redirect(endpoint) ?: return null
            val next = endpoint.resolve(location)
            if (next.scheme != "https" || !next.rawAuthority.equals("github.com", ignoreCase = true) ||
                next.rawQuery != null || next.rawFragment != null
            ) return null

            val match = releasePath.matchEntire(next.path) ?: return null
            val (repository, tag) = match.destructured
            if (tag.isNotEmpty()) {
                if (!repository.equals(current, ignoreCase = true)) return null
                return Release(tag, URI.create("https://github.com/$repository/releases/tag/$tag"))
            }
            current = repository
        }
        return null
    }

    companion object {
        private const val SLUG = """([a-zA-Z0-9-]+/(?!\.{1,2}(?:/|$))[a-zA-Z0-9_.-]+)"""
        private val repositoryPath = Regex("/$SLUG")
        private val releasePath = Regex("""/$SLUG/releases/(?:latest|tag/([vV]?[0-9][a-zA-Z0-9.+-]*))""")

        fun from(source: String): GitHubRepository? {
            val uri = runCatching { URI.create(source.trim()) }.getOrNull() ?: return null
            if (!uri.rawAuthority.equals("github.com", ignoreCase = true) ||
                !(uri.scheme.equals("https", true) || uri.scheme.equals("http", true))
            ) return null
            val slug = uri.rawPath.removeSuffix("/").removeSuffix(".git")
            val repository = repositoryPath.matchEntire(slug)?.groupValues?.get(1) ?: return null
            return GitHubRepository(repository)
        }
    }
}

// SPW's runtime omits java.net.http. Read only the redirect, without a REST token or release body.
private fun requestRedirect(endpoint: URI): String? {
    val connection = endpoint.toURL().openConnection() as HttpURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.requestMethod = "HEAD"
        connection.connectTimeout = 4_000
        connection.readTimeout = 5_000
        connection.setRequestProperty("User-Agent", "Salt-Enhancement")
        when (connection.responseCode) {
            301, 302, 303, 307, 308 -> connection.getHeaderField("Location")
            else -> null
        }
    } finally {
        connection.disconnect()
    }
}
