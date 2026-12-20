package dev.gaboron.enhancement.cli

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Win32Exception
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinError
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinNT.HANDLE
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary

/** One bounded message per connection. Give only the current Windows user access. */
internal class CommandPipe : AutoCloseable {
    private val kernel = Kernel32.INSTANCE
    private val io = Native.load("kernel32", PipeIO::class.java)
    private val pipe = open()
    private val shutdown = eventOrClose(pipe)
    private val completed = eventOrClose(shutdown, pipe)
    @Volatile private var stopping = false
    private var released = false

    private fun eventOrClose(vararg acquired: HANDLE): HANDLE {
        kernel.CreateEvent(null, true, false, null)?.let { return it }
        val failure = Win32Exception(Native.getLastError())
        acquired.forEach { kernel.CloseHandle(it) }
        throw failure
    }

    private fun open(): HANDLE {
        val sid = currentSid()
        val instance = System.getenv("SPW_CLI_INSTANCE").orEmpty()
        require(instance.matches(Regex("[a-zA-Z0-9_-]{0,48}"))) { "SPW_CLI_INSTANCE 无效" }
        val suffix = if (instance.isEmpty()) "" else ".$instance"
        val security = Native.load("advapi32", Security::class.java)
        val descriptor = PointerByReference()
        if (!security.ConvertStringSecurityDescriptorToSecurityDescriptorW(
                WString("D:P(A;;GA;;;$sid)"), 1, descriptor, null
            )) throw Win32Exception(Native.getLastError())
        try {
            val attributes = WinBase.SECURITY_ATTRIBUTES().apply { lpSecurityDescriptor = descriptor.value }
            val handle = kernel.CreateNamedPipe(
                "\\\\.\\pipe\\SaltEnhancement.v1.$sid$suffix",
                WinBase.PIPE_ACCESS_DUPLEX or WinNT.FILE_FLAG_OVERLAPPED or FILE_FLAG_FIRST_PIPE_INSTANCE,
                WinBase.PIPE_TYPE_MESSAGE or WinBase.PIPE_READMODE_MESSAGE or WinBase.PIPE_REJECT_REMOTE_CLIENTS,
                1, 16384, REQUEST_LIMIT, 0, attributes
            )
            if (handle == WinBase.INVALID_HANDLE_VALUE) throw Win32Exception(Native.getLastError())
            return handle
        } finally {
            kernel.LocalFree(descriptor.value)
        }
    }

    private fun currentSid(): String {
        val token = WinNT.HANDLEByReference()
        if (!Advapi32.INSTANCE.OpenProcessToken(kernel.GetCurrentProcess(), WinNT.TOKEN_QUERY, token)) {
            throw Win32Exception(Native.getLastError())
        }
        try {
            return Advapi32Util.getTokenAccount(token.value).sidString
        } finally {
            kernel.CloseHandle(token.value)
        }
    }

    fun serve(dispatch: (String) -> String) {
        Memory(REQUEST_LIMIT.toLong()).use { buffer ->
            while (!stopping) {
                try {
                    if (transfer(WinBase.INFINITE) { op, _ -> io.ConnectNamedPipe(pipe, op) } < 0) continue
                    val length = transfer { op, count -> io.ReadFile(pipe, buffer, REQUEST_LIMIT, count, op) }
                    if (length <= 0 || stopping) continue

                    val reply = dispatch(buffer.getByteArray(0, length).decodeToString()).encodeToByteArray()
                    val bytes = if (reply.size <= RESPONSE_LIMIT) reply else "1 输出超过 1 MiB。".encodeToByteArray()
                    val written = Memory(bytes.size.toLong()).use { response ->
                        response.write(0, bytes, 0, bytes.size)
                        transfer { op, count -> io.WriteFile(pipe, response, bytes.size, count, op) }
                    }
                    if (written < 0) continue

                    // Disconnect discards unread bytes. Wait for the client to read and close,
                    // without letting a stalled client block shutdown or subsequent commands.
                    transfer { op, count -> io.ReadFile(pipe, buffer, 1, count, op) }
                } finally {
                    kernel.DisconnectNamedPipe(pipe)
                }
            }
        }
    }

    // Keep native buffers alive through completion, including after a cancellation request.
    private fun transfer(timeout: Int = 1500, start: (Pointer, IntByReference) -> Boolean): Int {
        if (stopping) return -1
        val operation = WinBase.OVERLAPPED().apply {
            hEvent = completed
            write()
        }.pointer
        val count = IntByReference()
        if (start(operation, count)) return count.value
        when (val error = Native.getLastError()) {
            WinError.ERROR_PIPE_CONNECTED -> return 0
            WinError.ERROR_IO_PENDING -> Unit
            WinError.ERROR_BROKEN_PIPE, WinError.ERROR_NO_DATA, WinError.ERROR_MORE_DATA,
            WinError.ERROR_PIPE_NOT_CONNECTED -> return -1
            else -> throw Win32Exception(error)
        }
        val result = kernel.WaitForMultipleObjects(2, arrayOf(shutdown, completed), false, timeout)
        if (result != WinBase.WAIT_OBJECT_0 + 1) {
            io.CancelIoEx(pipe, operation)
            io.GetOverlappedResult(pipe, operation, count, true)
            return -1
        }
        return if (io.GetOverlappedResult(pipe, operation, count, false)) count.value else -1
    }

    @Synchronized
    fun stop() {
        if (released) return
        stopping = true
        kernel.SetEvent(shutdown)
    }

    @Synchronized
    override fun close() {
        if (released) return
        released = true
        kernel.CloseHandle(completed)
        kernel.CloseHandle(shutdown)
        kernel.CloseHandle(pipe)
    }

    // JNA's byte-array overloads copy only for the duration of the native call.
    private interface PipeIO : StdCallLibrary {
        fun ConnectNamedPipe(pipe: HANDLE, op: Pointer): Boolean
        fun ReadFile(pipe: HANDLE, data: Pointer, size: Int, count: IntByReference, op: Pointer): Boolean
        fun WriteFile(pipe: HANDLE, data: Pointer, size: Int, count: IntByReference, op: Pointer): Boolean
        fun GetOverlappedResult(pipe: HANDLE, op: Pointer, count: IntByReference, wait: Boolean): Boolean
        fun CancelIoEx(pipe: HANDLE, op: Pointer): Boolean
    }

    private interface Security : StdCallLibrary {
        fun ConvertStringSecurityDescriptorToSecurityDescriptorW(
            sddl: WString, version: Int, descriptor: PointerByReference, size: IntByReference?
        ): Boolean
    }

    private companion object {
        const val FILE_FLAG_FIRST_PIPE_INSTANCE = 0x00080000
        const val REQUEST_LIMIT = 512
        const val RESPONSE_LIMIT = 1024 * 1024
    }
}
