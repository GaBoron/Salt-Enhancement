package dev.gaboron.enhancement.windows

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WinDef.DWORD
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.nio.file.Path

/** IShellLinkW, IPersistFile and IPropertyStore on the caller's COM thread. */
internal class WindowsShellLink : AutoCloseable {
    private val link: ComPointer
    private val uninitialize: Boolean

    init {
        val result = Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED).toInt()
        // RPC_E_CHANGED_MODE means the caller owns an existing MTA.
        if (result != 0x80010106.toInt()) checkResult(result)
        uninitialize = result >= 0
        try {
            val pointer = PointerByReference()
            checkResult(Ole32.INSTANCE.CoCreateInstance(CLSID, null, 1, IID_LINK, pointer).toInt())
            link = ComPointer(pointer.value)
        } catch (error: Throwable) {
            if (uninitialize) Ole32.INSTANCE.CoUninitialize()
            throw error
        }
    }

    fun write(path: Path, host: HostApplication) {
        setPlayer(host.executable)
        bindAndSave(path, host)
    }

    /** Send To leaves arguments empty so Explorer can append the entire drop in one launch. */
    fun writeLauncher(path: Path, executable: Path, arguments: String = "") {
        setPlayer(executable, arguments)
        save(path)
    }

    private fun setPlayer(executable: Path, arguments: String = "") {
        link.call(20, WString(executable.toString())) // SetPath
        link.call(9, WString(executable.parent.toString()))
        link.call(11, WString(arguments))
        link.call(7, WString(PLAYER_NAME))
    }

    fun bindExisting(path: Path, host: HostApplication) {
        load(path, writable = true)
        bindAndSave(path, host)
    }

    fun retargetExisting(path: Path, host: HostApplication) {
        load(path, writable = true)
        write(path, host)
    }

    private fun bindAndSave(path: Path, host: HostApplication) {
        link.call(17, WString(host.icon.toString()), 0)
        link.query(IID_PROPERTIES).use { properties ->
            variant().use { value ->
                Memory((host.appId.length + 1L) * Native.WCHAR_SIZE).use { text ->
                    text.setWideString(0, host.appId)
                    value.setShort(0, VT_LPWSTR)
                    value.setPointer(8, text)
                    properties.call(6, AppIdProperty(), value)
                    properties.call(7) // Commit
                }
            }
        }
        save(path)
    }

    private fun save(path: Path) {
        link.query(IID_PERSIST).use { it.call(6, WString(path.toString()), 1) }
    }

    private fun load(path: Path, writable: Boolean = false) {
        link.query(IID_PERSIST).use { it.call(5, WString(path.toString()), if (writable) 2 else 0) }
    }

    data class Destination(val target: String, val arguments: String)
    data class Identity(val appId: String, val iconMatches: Boolean, val destination: Destination)

    fun readDestination(path: Path): Destination {
        load(path)
        return destination()
    }

    private fun destination(): Destination {
        val target = CharArray(32768)
        val arguments = CharArray(32768)
        link.call(3, target, target.size, Pointer.NULL, 0)
        link.call(10, arguments, arguments.size)
        return Destination(Native.toString(target), Native.toString(arguments))
    }

    fun readIdentity(path: Path, icon: Path): Identity {
        load(path)
        val appId = link.query(IID_PROPERTIES).use { properties ->
            variant().use { value ->
                properties.call(5, AppIdProperty(), value)
                check(value.getShort(0) == VT_LPWSTR) { "快捷方式未保存字符串应用 ID" }
                val text = value.getPointer(8)
                try {
                    text.getWideString(0)
                } finally {
                    Ole32.INSTANCE.CoTaskMemFree(text)
                }
            }
        }
        val buffer = CharArray(32768)
        val index = IntByReference()
        link.call(16, buffer, buffer.size, index)
        val iconPath = Native.toString(buffer)
        val matches = iconPath.isNotBlank() && index.value == 0 && Path.of(iconPath).toAbsolutePath().normalize() == icon
        return Identity(appId, matches, destination())
    }

    override fun close() {
        try {
            link.close()
        } finally {
            if (uninitialize) Ole32.INSTANCE.CoUninitialize()
        }
    }

    @Structure.FieldOrder("fmtid", "pid")
    class AppIdProperty : Structure() {
        @JvmField var fmtid = Guid.GUID("{9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3}")
        @JvmField var pid = DWORD(5)
    }

    private class ComPointer(pointer: Pointer) : Unknown(pointer), AutoCloseable {
        fun call(slot: Int, vararg arguments: Any?) {
            checkResult(_invokeNativeInt(slot, arrayOf(pointer, *arguments)))
        }

        fun query(iid: String): ComPointer {
            val result = PointerByReference()
            checkResult(QueryInterface(Guid.REFIID(Guid.IID(iid)), result).toInt())
            return ComPointer(result.value)
        }

        override fun close() {
            Release()
        }
    }

    private companion object {
        val CLSID = Guid.GUID("{00021401-0000-0000-C000-000000000046}")
        val IID_LINK = Guid.GUID("{000214F9-0000-0000-C000-000000000046}")
        const val IID_PROPERTIES = "{886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99}"
        const val IID_PERSIST = "{0000010B-0000-0000-C000-000000000046}"
        const val VT_LPWSTR: Short = 31

        // PROPVARIANT stores the pointer at byte 8 on both architectures.
        fun variant() = Memory(if (Native.POINTER_SIZE == 8) 24L else 16L).apply { clear() }
        fun checkResult(hr: Int) {
            check(hr >= 0) { "Windows Shell HRESULT 0x" + hr.toUInt().toString(16) }
        }
    }
}
