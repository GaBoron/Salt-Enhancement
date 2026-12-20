@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.enhancement.updates

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.Button
import com.moriafly.salt.ui.ButtonAppearance
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.dialog.AdaptiveDialogSize
import com.moriafly.salt.ui.dialog.BasicAdaptiveDialog
import dev.gaboron.enhancement.ui.AppDialog
import dev.gaboron.enhancement.workshopPluginManager
import kotlinx.coroutines.CancellationException

internal class PluginUpdatePrompt(
    private val warn: (String) -> Unit,
    private val checkUpdates: suspend () -> List<PluginUpdate> = {
        findPluginUpdates(workshopPluginManager().plugins)
    }
) : AppDialog() {
    private var updates by mutableStateOf<List<PluginUpdate>?>(null)

    @Composable
    override fun Content() {
        // Start once the main UI is ready, after Workshop has registered the other plugins.
        LaunchedEffect(this) {
            if (updates != null) return@LaunchedEffect
            try {
                val found = checkUpdates()
                if (found.isEmpty()) close() else updates = found
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failed(failure)
            } catch (failure: LinkageError) {
                failed(failure)
            }
        }
        val found = updates ?: return
        val browser = LocalUriHandler.current
        BasicAdaptiveDialog(::close, AdaptiveDialogSize.Standard) {
            UpdateList(found, ::close) { update ->
                try {
                    browser.openUri(update.release.page.toString())
                } catch (failure: Exception) {
                    warn("无法打开 GitHub，请检查默认浏览器设置。")
                }
            }
        }
    }

    private fun failed(failure: Throwable) {
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法检查插件更新", failure)
        close()
        warn("无法读取本地插件，请检查 Salt Enhancement 与当前 SPW 版本是否兼容。")
    }
}

@Composable
private fun UpdateList(updates: List<PluginUpdate>, dismiss: () -> Unit, open: (PluginUpdate) -> Unit) {
    Column(
        Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 520.dp)
            .clip(SaltTheme.shapes.large).background(SaltTheme.colors.popup)
    ) {
        val title = if (updates.size == 1) "发现插件更新" else "${updates.size} 个插件有更新"
        Text(title, Modifier.padding(20.dp).semantics { heading() }, style = SaltTheme.textStyles.largeTitle)
        ItemDivider()
        Box(Modifier.weight(1f, fill = false)) {
            val scroll = rememberScrollState()
            Column(Modifier.verticalScroll(scroll)) {
                for (update in updates) UpdateRow(update) { open(update) }
            }
            Box(Modifier.matchParentSize()) {
                VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd))
            }
        }
        ItemDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "前往 GitHub 下载后，在创意工坊导入插件。", Modifier.weight(1f),
                style = SaltTheme.textStyles.sub, color = SaltTheme.colors.subText
            )
            Button(onClick = dismiss, text = "关闭", appearance = ButtonAppearance.Plain)
        }
    }
}

@Composable
private fun UpdateRow(update: PluginUpdate, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(update.name, style = SaltTheme.textStyles.main, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${update.installed} → ${update.release.tag}",
                style = SaltTheme.textStyles.sub, color = SaltTheme.colors.subText
            )
        }
        Button(
            onClick = open,
            text = "查看发布页",
            modifier = Modifier.semantics { contentDescription = "查看 ${update.name} 的发布页" }
        )
    }
}
