package dev.gaboron.enhancement.smtc

import androidx.compose.runtime.Composable
import com.moriafly.salt.ui.dialog.YesDialog
import dev.gaboron.enhancement.ui.AppDialog

internal class RestartPrompt : AppDialog() {
    @Composable
    override fun Content() {
        YesDialog(
            onDismissRequest = ::close,
            title = "SMTC 修复已完成",
            content = "请完全退出椒盐，再从 Steam 打开，让 Windows 媒体控制重新读取应用名称和图标。",
            confirmText = "知道了"
        )
    }
}
