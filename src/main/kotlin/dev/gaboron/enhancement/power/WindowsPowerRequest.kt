package dev.gaboron.enhancement.power

import com.sun.jna.Native
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinNT.HANDLE
import com.sun.jna.win32.StdCallLibrary

@Structure.FieldOrder("version", "flags", "reason", "padding")
internal class ReasonContext : Structure() {
    @JvmField var version = 0
    @JvmField var flags = 1 // POWER_REQUEST_CONTEXT_SIMPLE_STRING
    @JvmField var reason = WString("Salt Enhancement：椒盐播放页正在前台显示")
    // The union must also fit Detailed (two pointers and two DWORDs).
    @JvmField var padding = ByteArray(Native.POINTER_SIZE + 8)
}

internal interface PowerApi : StdCallLibrary {
    fun PowerCreateRequest(context: ReasonContext): HANDLE?
    fun PowerSetRequest(handle: HANDLE, type: Int): Boolean
    fun PowerClearRequest(handle: HANDLE, type: Int): Boolean
    fun CloseHandle(handle: HANDLE): Boolean
}

/** One handle per foreground session. No thread affinity or persistent power settings. */
internal class WindowsPowerRequest(private val api: PowerApi = kernel) : AutoCloseable {
    private val handle = api.PowerCreateRequest(ReasonContext())?.takeUnless { it == WinBase.INVALID_HANDLE_VALUE }
        ?: error("PowerCreateRequest failed: ${Native.getLastError()}")
    private var system = false
    private var display = false
    private var closed = false

    init {
        try {
            system = api.PowerSetRequest(handle, SYSTEM_REQUIRED)
            checkWin32(system, "PowerSetRequest(system)")
            display = api.PowerSetRequest(handle, DISPLAY_REQUIRED)
            checkWin32(display, "PowerSetRequest(display)")
        } catch (failure: Throwable) {
            runCatching(::close).onFailure(failure::addSuppressed)
            throw failure
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            if (display) checkWin32(api.PowerClearRequest(handle, DISPLAY_REQUIRED), "PowerClearRequest(display)")
        } finally {
            try {
                if (system) checkWin32(api.PowerClearRequest(handle, SYSTEM_REQUIRED), "PowerClearRequest(system)")
            } finally {
                checkWin32(api.CloseHandle(handle), "CloseHandle")
            }
        }
    }

    private companion object {
        const val DISPLAY_REQUIRED = 0
        const val SYSTEM_REQUIRED = 1
        val kernel: PowerApi by lazy { Native.load("kernel32", PowerApi::class.java) }

        fun checkWin32(ok: Boolean, operation: String) {
            check(ok) { "$operation failed: ${Native.getLastError()}" }
        }
    }
}
