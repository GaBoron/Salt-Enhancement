package dev.gaboron.enhancement.smtc

import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.Shell32
import com.sun.jna.ptr.PointerByReference
import java.nio.file.Files
import java.nio.file.Path

internal data class HostApplication(val executable: Path, val icon: Path, val appId: String) {
    companion object {
        fun current(): HostApplication {
            val exe = Path.of(ProcessHandle.current().info().command().orElseThrow()).toAbsolutePath().normalize()
            check(exe.fileName.toString().equals("Salt Player for Windows.exe", ignoreCase = true)) {
                "当前进程不是椒盐播放器"
            }
            val icon = exe.parent.resolve("app/resources/icon.ico")
            check(Files.isRegularFile(icon)) { "未找到椒盐图标 $icon" }

            val explicit = PointerByReference()
            val result = Shell32.INSTANCE.GetCurrentProcessExplicitAppUserModelID(explicit)
            val pointer = explicit.value
            val id = if (result.toInt() >= 0 && pointer != null) {
                try {
                    pointer.getWideString(0)
                } finally {
                    Ole32.INSTANCE.CoTaskMemFree(pointer)
                }
            } else exe.fileName.toString()
            return HostApplication(exe, icon, checkedAppId(id))
        }

        fun checkedAppId(id: String): String {
            require(id.isNotBlank() && id.length <= 128 && id.none { it < ' ' || it == '\\' || it == '/' }) {
                "无效的应用 ID"
            }
            return id
        }
    }
}
