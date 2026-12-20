package dev.gaboron.enhancement.windows

import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Explorer invokes a static file command once per selection item. Send To instead delivers the
 * complete selection to the executable's drop target, so SPW replaces its queue only once.
 */
internal class SendToShortcut(folder: Path, state: Path) {
    private val link = folder.resolve("$PLAYER_NAME.lnk")
    private val snapshot = state.resolve("send-to.bin")
    private val shell = ShellChanges

    fun install(executable: Path) {
        val replace = !Files.notExists(link, NOFOLLOW_LINKS)
        if (replace) {
            check(Files.isRegularFile(link, NOFOLLOW_LINKS)) { "发送到入口已被占用" }
            val current = WindowsShellLink().use { it.readDestination(link) }
            // Also accept an equivalent shortcut supplied by the user, without taking ownership.
            if (current.arguments.isEmpty() && Path.of(current.target) == executable) return
            check(owned()) { "发送到快捷方式已更改，保留现有文件" }
        }

        Files.createDirectories(link.parent)
        Files.createDirectories(snapshot.parent)
        val prepared = Files.createTempFile(link.parent, ".salt-", ".lnk")
        try {
            WindowsShellLink().use { it.writeLauncher(prepared, executable) }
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

    companion object {
        fun current(): SendToShortcut {
            val folder = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_SendTo)
            val local = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData)
            return SendToShortcut(Path.of(folder), Path.of(local, "Salt Enhancement"))
        }
    }
}
