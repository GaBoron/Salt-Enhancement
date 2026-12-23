package dev.gaboron.enhancement.windows

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Keep a byte-for-byte snapshot so external edits survive updates and removal. */
internal class ManagedShortcut(private val link: Path, private val snapshot: Path) {
    private val shell = ShellChanges

    fun install(executable: Path, arguments: String = "") {
        val replace = !Files.notExists(link, NOFOLLOW_LINKS)
        if (replace) {
            check(Files.isRegularFile(link, NOFOLLOW_LINKS)) { "快捷方式路径已被占用" }
            val current = WindowsShellLink().use { it.readDestination(link) }
            // Also accept an equivalent shortcut supplied by the user, without taking ownership.
            if (current.arguments == arguments && Path.of(current.target) == executable) return
            check(owned()) { "快捷方式已更改，保留现有文件" }
        }

        Files.createDirectories(link.parent)
        Files.createDirectories(snapshot.parent)
        val prepared = Files.createTempFile(link.parent, ".salt-", ".tmp")
        try {
            WindowsShellLink().use { it.writeLauncher(prepared, executable, arguments) }
            val previous = if (replace) Files.readAllBytes(snapshot) else null
            if (replace) check(owned())
            // Record exactly what we publish. A later user edit must survive a disable or update.
            Files.copy(prepared, snapshot, REPLACE_EXISTING)
            try {
                if (replace) Files.move(prepared, link, ATOMIC_MOVE, REPLACE_EXISTING)
                else Files.move(prepared, link) // Do not replace a competing file.
            } catch (failure: Throwable) {
                runCatching {
                    if (previous == null) Files.deleteIfExists(snapshot) else Files.write(snapshot, previous)
                }.onFailure(failure::addSuppressed)
                throw failure
            }
            shell.file(link, if (replace) 0x2000 else 2)
        } finally {
            Files.deleteIfExists(prepared)
        }
    }

    fun revoke() {
        if (owned()) {
            Files.delete(link)
            shell.file(link, 4)
        }
        Files.deleteIfExists(snapshot)
    }

    private fun owned() = Files.isRegularFile(link, NOFOLLOW_LINKS) &&
        Files.isRegularFile(snapshot, NOFOLLOW_LINKS) && Files.mismatch(link, snapshot) == -1L
}
