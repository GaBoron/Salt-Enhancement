@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.shortcuts

import io.github.gaboron.spwhooks.navigation.Screen

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.player.PlaybackProgress
import dev.gaboron.enhancement.player.PlaybackSpeed
import kotlin.math.roundToInt

internal fun shortcutActions(playback: WorkshopApi.Playback): List<Shortcut> = buildList {
    add(Shortcut("play", "播放", playback::play))
    add(Shortcut("pause", "暂停", playback::pause))
    add(Shortcut("seek-start", "回到曲首") { playback.seekTo(0) })

    // Resolve desktop-only features separately so a changed host method doesn't break unrelated actions.
    fun desktop(feature: String, actions: MutableList<Shortcut>.() -> Unit) {
        fun skipped(error: Throwable) {
            System.getLogger(Shortcut::class.java.name).log(System.Logger.Level.WARNING, "跳过${feature}快捷键", error)
        }
        try {
            addAll(buildList(actions))
        } catch (error: Exception) {
            skipped(error)
        } catch (error: LinkageError) {
            skipped(error)
        }
    }

    desktop("进度与歌词") {
        val progress = PlaybackProgress()
        fun seek(target: (Long, Long) -> Long?) {
            val (position, duration) = progress.read()
            if (duration <= 0 || position < 0) return
            val destination = target(position, duration) ?: return
            playback.seekTo(destination.coerceIn(0, duration))
        }
        add(Shortcut("seek-back-30", "快退 30 秒") { seek { position, _ -> position - 30_000 } })
        add(Shortcut("seek-forward-30", "快进 30 秒") { seek { position, _ -> position + 30_000 } })
        fun lyric(id: String, title: String, offset: Int) {
            add(Shortcut(id, title) {
                seek { position, duration -> lyricTarget(playback.getLyricsLines(), position, duration, offset) }
            })
        }
        lyric("previous-lyric", "跳到上一句歌词", -1)
        lyric("current-lyric", "回到当前歌词句首", 0)
        lyric("next-lyric", "跳到下一句歌词", 1)
    }
    desktop("播放模式") {
        val modes = PlaybackModes()
        add(Shortcut("cycle-mode", "切换播放模式", modes::cycle))
        add(Shortcut("sequential", "顺序播放", modes.select("CircleEnd")))
        add(Shortcut("repeat-all", "列表循环", modes.select("Circle")))
        add(Shortcut("repeat-one", "单曲循环", modes.select("RepeatOne")))
        add(Shortcut("shuffle", "随机播放", modes.select("Random")))
    }
    desktop("播放速度") {
        val speed = PlaybackSpeed()
        add(Shortcut("speed-down", "播放速度降低 0.1 倍") { speed.set(steppedSpeed(speed.get(), -0.1f)) })
        add(Shortcut("speed-up", "播放速度提高 0.1 倍") { speed.set(steppedSpeed(speed.get(), 0.1f)) })
        add(Shortcut("speed-reset", "恢复原速") { speed.set(1f) })
    }
    desktop("窗口与歌词") {
        val ui = WindowSettings()
        add(Shortcut("toggle-sidebar", "展开 / 收起侧栏", ui.toggle("MainSidebarExpanded")))
        add(Shortcut("toggle-topmost", "切换窗口置顶", ui.toggle("AlwaysOnTop")))
        add(Shortcut("toggle-floating-bar", "切换浮动胶囊迷你播放条", ui.toggle("FloatingMiniPlayer")))
        add(Shortcut("toggle-next-line", "显示 / 隐藏桌面歌词下一句", ui.toggle("ShowDesktopLyricsNextLine")))
    }
    desktop("页面导航") {
        val ui = PageNavigation()
        add(Shortcut("collapse-player", "收起播放页", ui::collapse))
        add(Shortcut("open-tracks", "打开音轨", ui.open(Screen.Track)))
        add(Shortcut("open-albums", "打开专辑", ui.open(Screen.Album)))
        add(Shortcut("open-artists", "打开艺术家", ui.open(Screen.Artist)))
        add(Shortcut("open-folders", "打开文件夹", ui.open(Screen.Folder)))
        add(Shortcut("open-effects", "打开音效设置", ui.open(Screen.SoundEffects)))
        add(Shortcut("open-settings", "打开设置", ui.open(Screen.Settings)))
        add(Shortcut("open-workshop", "打开创意工坊", ui.open(Screen.Workshop)))
        add(Shortcut("open-shortcuts", "打开键盘快捷键设置", ui.open(Screen.KeyboardShortcut)))
    }
}

// Overlapping voices and translations can share a start time. Each key press moves to a distinct cue.
internal fun lyricTarget(lines: List<LyricsLine>, position: Long, duration: Long, offset: Int): Long? {
    // Input can be out of order. Keep the two latest distinct starts at or before
    // the playhead and the earliest one after it, without sorting the whole song.
    var previous = -1L
    var current = -1L
    var next = duration
    for (line in lines) {
        val start = line.startTime
        if (start < 0 || start >= next || line.pureMainText.isBlank()) continue
        when {
            start > position -> next = start
            start > current -> {
                previous = current
                current = start
            }
            start < current && start > previous -> previous = start
        }
    }
    return when (offset) {
        -1 -> previous.takeIf { it >= 0 }
        0 -> current.takeIf { it >= 0 }
        1 -> next.takeIf { it < duration }
        else -> null
    }
}

// Match the desktop speed editor's two decimal places and range, including custom rates like 1.25.
internal fun steppedSpeed(rate: Float, delta: Float) =
    ((rate + delta).coerceIn(0.5f, 4f) * 100).roundToInt() / 100f
