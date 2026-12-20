package dev.gaboron.enhancement.windows

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32Util as Registry
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import dev.gaboron.enhancement.audio.AudioFormats
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Exercise the real Shell with random file types, without opening a file or changing audio defaults. */
internal fun checkOpenWith(temp: Path) {
    val basic = WindowsOpenWith.extensions(null)
    check(basic.containsAll(listOf("mp3", "flac", "wav", "m4a", "ogg", "opus")))
    check("wma" !in basic && "cda" !in basic)
    check(WindowsOpenWith.extensions(AudioFormats(false, true)) == basic)
    val extra = WindowsOpenWith.extensions(AudioFormats(true, true))
    check("wma" in extra && "m4b" in extra && "mp4" !in extra && "m4s" !in extra)

    val exe = Path.of(System.getProperty("compose.application.resources.dir"))
        .parent.parent.resolve("Salt Player for Windows.exe")
    check(Files.isRegularFile(exe))
    checkSendTo(temp, exe)
    val suffix = UUID.randomUUID().toString().replace("-", "").take(12)
    val progId = "Salt.Test.$suffix"
    val first = "spw$suffix"
    val second = "spw2$suffix"
    val classes = "Software\\Classes"
    val root = "$classes\\$progId"
    val command = "$root\\shell\\open\\command"
    val candidates = "$classes\\.$first\\OpenWithProgids"
    val registration = OpenWithRegistration(progId)
    fun read(key: String, name: String = "") = Registry.registryGetStringValue(HKEY_CURRENT_USER, key, name)
    fun exists(key: String) = Registry.registryKeyExists(HKEY_CURRENT_USER, key)
    check(!exists(root) && !exists("$classes\\.$first") && !exists("$classes\\.$second"))
    try {
        Registry.registryCreateKey(HKEY_CURRENT_USER, candidates)
        Registry.registrySetStringValue(HKEY_CURRENT_USER, "$classes\\.$first", "", "Other.Default")
        Registry.registrySetStringValue(HKEY_CURRENT_USER, candidates, "Other.App", "")
        registration.install(exe, setOf(first, second))
        check(read(command) == "\"$exe\" \"%1\"" && read(candidates, progId) == "")
        check(read("$classes\\.$first") == "Other.Default" && read(candidates, "Other.App") == "")
        val apps = recommendedApps(".$second")
        check(apps["Salt Player for Windows"].equals(exe.toString(), ignoreCase = true)) {
            "Unexpected Open with recommendations: $apps"
        }

        val resumed = OpenWithRegistration(progId)
        resumed.install(exe, setOf(second, first))
        val moved = Path.of("C:\\音乐 应用\\Salt Player for Windows.exe")
        resumed.install(moved, setOf(first))
        check(read(command) == "\"$moved\" \"%1\"")
        check(!Registry.registryValueExists(HKEY_CURRENT_USER, "$classes\\.$second\\OpenWithProgids", progId))
        check("Salt Player for Windows" !in recommendedApps(".$second"))
        resumed.revoke()
        check(!exists(root) && !Registry.registryValueExists(HKEY_CURRENT_USER, candidates, progId))
        check(read("$classes\\.$first") == "Other.Default" && read(candidates, "Other.App") == "")

        Registry.registrySetStringValue(HKEY_CURRENT_USER, candidates, progId, "existing")
        check(runCatching { registration.install(exe, setOf(first)) }.isFailure)
        check(read(candidates, progId) == "existing" && !exists(root))
        Registry.registryDeleteValue(HKEY_CURRENT_USER, candidates, progId)
        registration.install(exe, setOf(first))
        Registry.registrySetStringValue(HKEY_CURRENT_USER, command, "", "external edit")
        check(runCatching { registration.install(exe, setOf(first)) }.isFailure)
        registration.revoke()
        check(read(command) == "external edit" && !Registry.registryValueExists(HKEY_CURRENT_USER, candidates, progId))
        println("Windows recommended Salt Player and preserved existing defaults, other apps and external changes")
    } finally {
        for (key in listOf(command, "$root\\shell\\open", "$root\\shell", "$root\\DefaultIcon", "$root\\Application",
            root, candidates, "$classes\\.$first", "$classes\\.$second\\OpenWithProgids", "$classes\\.$second")) {
            if (exists(key)) Registry.registryDeleteKey(HKEY_CURRENT_USER, key)
        }
    }
}

private fun checkSendTo(temp: Path, player: Path) {
    val folder = temp.resolve("Test SendTo")
    val state = temp.resolve("shortcut-state")
    val link = folder.resolve("Salt Player for Windows.lnk")
    val other = Path.of(System.getProperty("java.home"), "bin", "javaw.exe")
    fun shortcut() = SendToShortcut(folder, state)
    fun destination() = WindowsShellLink().use { it.readDestination(link) }

    shortcut().install(other)
    shortcut().install(player)
    check(destination() == WindowsShellLink.Destination(player.toString(), ""))
    val created = Files.readAllBytes(link)
    shortcut().install(player)
    check(created.contentEquals(Files.readAllBytes(link)))
    shortcut().revoke()
    check(Files.notExists(link))

    // An existing launcher is usable, but the plugin must not claim or remove it.
    WindowsShellLink().use { it.writeLauncher(link, player) }
    shortcut().install(player)
    shortcut().revoke()
    check(Files.isRegularFile(link))
    check(runCatching { shortcut().install(other) }.isFailure)
    check(destination().target == player.toString())
    Files.move(link, temp.resolve("personal.lnk"))

    shortcut().install(player)
    WindowsShellLink().use { it.writeLauncher(link, other) }
    shortcut().revoke()
    check(destination().target == other.toString())
    println("Send To targets SPW without fixed arguments, follows moves and preserves user shortcuts")
}

private interface Associations : StdCallLibrary {
    fun SHAssocEnumHandlers(extension: WString, filter: Int, handlers: PointerByReference): Int
}

private class ComObject(pointer: Pointer) : Unknown(pointer), AutoCloseable {
    fun call(slot: Int, vararg arguments: Any): Int = _invokeNativeInt(slot, arrayOf(pointer, *arguments))

    fun text(slot: Int): String {
        val result = PointerByReference()
        check(call(slot, result) == 0)
        return try {
            result.value.getWideString(0)
        } finally {
            Ole32.INSTANCE.CoTaskMemFree(result.value)
        }
    }

    override fun close() {
        Release()
    }
}

private fun recommendedApps(extension: String): Map<String, String> {
    val shell = Native.load("shell32", Associations::class.java)
    check(Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED).toInt() >= 0)
    try {
        val result = PointerByReference()
        check(shell.SHAssocEnumHandlers(WString(extension), 1, result) == 0) // ASSOC_FILTER_RECOMMENDED
        val apps = mutableMapOf<String, String>()
        ComObject(result.value).use { handlers ->
            val next = PointerByReference()
            while (handlers.call(3, 1, next, IntByReference()) == 0) { // IEnumAssocHandlers::Next
                ComObject(next.value).use { handler ->
                    apps[handler.text(4)] = handler.text(3) // IAssocHandler::GetUIName and GetName
                }
            }
        }
        return apps
    } finally {
        Ole32.INSTANCE.CoUninitialize()
    }
}
