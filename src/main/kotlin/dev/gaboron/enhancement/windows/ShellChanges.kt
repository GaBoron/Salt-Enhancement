package dev.gaboron.enhancement.windows

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.nio.file.Path

internal object ShellChanges {
    private const val SHCNE_ASSOCCHANGED = 0x08000000
    private const val SHCNF_PATHW = 5
    private const val SHCNF_FLUSHNOWAIT = 0x3000
    private val shell = Native.load("shell32", Shell::class.java)

    fun associations() = shell.SHChangeNotify(SHCNE_ASSOCCHANGED, SHCNF_FLUSHNOWAIT, null, null)

    fun file(path: Path, event: Int) =
        shell.SHChangeNotify(event, SHCNF_PATHW or 0x1000, WString(path.toString()), null)

    private interface Shell : StdCallLibrary {
        fun SHChangeNotify(event: Int, flags: Int, path: WString?, other: Pointer?)
    }
}
