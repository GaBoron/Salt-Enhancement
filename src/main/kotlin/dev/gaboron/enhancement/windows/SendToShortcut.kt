package dev.gaboron.enhancement.windows

import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import java.nio.file.Path

/**
 * Explorer invokes a static file command once per selection item. Send To instead delivers the
 * complete selection to the executable's drop target, so SPW replaces its queue only once.
 */
internal class SendToShortcut(folder: Path, state: Path) {
    private val shortcut = ManagedShortcut(folder.resolve("$PLAYER_NAME.lnk"), state.resolve("send-to.bin"))

    fun install(executable: Path) = shortcut.install(executable)
    fun revoke() = shortcut.revoke()

    companion object {
        fun current(): SendToShortcut {
            val folder = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_SendTo)
            val local = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData)
            return SendToShortcut(Path.of(folder), Path.of(local, "Salt Enhancement"))
        }
    }
}
