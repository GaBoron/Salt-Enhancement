package dev.gaboron.enhancement.windows

import java.nio.file.Path

internal const val PLAYER_NAME = "Salt Player for Windows"

internal fun currentPlayerExecutable(): Path {
    val exe = Path.of(ProcessHandle.current().info().command().orElseThrow()).toAbsolutePath().normalize()
    check(exe.fileName.toString().equals("$PLAYER_NAME.exe", ignoreCase = true)) {
        "当前进程不是椒盐播放器"
    }
    return exe
}
