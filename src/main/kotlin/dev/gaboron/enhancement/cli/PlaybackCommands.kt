@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.cli

import io.github.gaboron.spwhooks.playback.PlaybackWindow
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.player.LyricsCopyFormat
import dev.gaboron.enhancement.player.exportLyrics
import dev.gaboron.enhancement.player.plainLyrics
import dev.gaboron.enhancement.player.PlaybackProgress
import dev.gaboron.enhancement.player.PlaybackSpeed
import dev.gaboron.enhancement.player.PlayerVolume
import dev.gaboron.enhancement.shortcuts.lyricTarget
import dev.gaboron.enhancement.shortcuts.shortcutActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

internal class PlaybackCommands {
    private val playback by lazy { WorkshopApi.playback }
    private val progress by lazy { PlaybackProgress() }
    private val volume by lazy { PlayerVolume() }
    private val speed by lazy { PlaybackSpeed() }
    private val shortcuts by lazy { shortcutActions(playback).associateBy { it.id } }
    private val library by lazy { LibraryCommands() }
    private val windows by lazy { CliWindows() }

    suspend fun execute(request: String): String {
        if (request.isBlank() || request.any(Char::isISOControl)) invalid()
        val command = request.substringBefore(' ')
        val argument = request.substringAfter(' ', "")
        if (' ' in request && argument.isBlank()) invalid()
        if (command == "search" || command == "enqueue" || command == "play-next" ||
            (command == "play" && argument.isNotEmpty())
        ) return library.execute(command, argument)

        // Workshop can synchronously query the library for metadata. Keep reads off the UI thread.
        if (argument.isNotEmpty() && command !in setOf("seek", "volume", "speed", "desktop-lyrics", "lyrics")) invalid()
        return when (command) {
            "status" -> status()
            "lyrics" -> lyrics(argument)
            "lyric" -> currentLyric()
            else -> withContext(Dispatchers.Main) { control(command, argument) }
        }
    }

    private fun status(): String {
        val granted = canReadLibrary()
        val item = if (granted) playback.getCurrentMediaItem() else null
        val (position, duration) = progress.read()
        return buildJsonObject {
            put("playing", playback.isPlaying())
            put("positionMs", position.coerceAtLeast(0))
            put("durationMs", duration.coerceAtLeast(0))
            put("volume", (volume.volume * 100).roundToInt())
            put("speed", if (progress.media.value != null) speed.get() else null)
            put("libraryRead", granted)
            put("id", item?.id)
            put("title", item?.title)
            put("artist", item?.artist)
            put("album", item?.album)
        }.toString()
    }

    private fun control(command: String, argument: String): String {
        when (command) {
            "play" -> playback.play()
            "pause" -> playback.pause()
            "toggle" -> if (playback.isPlaying()) playback.pause() else playback.play()
            "next" -> playback.next()
            "previous" -> playback.previous()
            "stop" -> PlaybackWindow.stop()
            "seek", "seek-forward-30", "seek-back-30" -> {
                val input = when (command) {
                    "seek-forward-30" -> "+30"
                    "seek-back-30" -> "-30"
                    else -> argument
                }
                val (position, duration) = progress.read()
                playback.seekTo(seekTarget(input, position, duration))
            }
            "volume" -> {
                if (argument.isEmpty()) return (volume.volume * 100).roundToInt().toString()
                volume.restore(volumeTarget(argument, volume.volume))
            }
            "mute" -> volume.restore(0f)
            "speed" -> {
                if (argument.isEmpty()) return speed.get().toString()
                speed.set(speedTarget(argument))
            }
            "previous-lyric" -> playback.seekTo(cue(-1))
            "current-lyric" -> playback.seekTo(cue(0))
            "next-lyric" -> playback.seekTo(cue(1))
            "show", "hide" -> windows.show(command == "show")
            "desktop-lyrics" -> windows.lyrics(argument)
            else -> {
                val shortcut = shortcuts[command] ?: invalid("不支持此命令，请检查插件版本或运行 spw --help。")
                shortcut.run()
            }
        }
        return "ok"
    }

    private fun cue(offset: Int): Long {
        val (position, duration) = progress.read()
        return lyricTarget(playback.getLyricsLines(), position, duration, offset)
            ?: throw CliFailure("没有可跳转的歌词行。")
    }

    private fun currentLyric(): String {
        val lines = playback.getLyricsLines()
        val (position, duration) = progress.read()
        val start = lyricTarget(lines, position, duration, 0) ?: throw CliFailure("当前没有歌词。")
        val active = lines.filter {
            it.startTime == start && (it.endTime <= start || position < it.endTime)
        }
        return plainLyrics(active).ifBlank { throw CliFailure("当前没有歌词。") }
    }

    private fun lyrics(argument: String): String {
        val format = when (argument.lowercase()) {
            "", "text", "txt" -> null
            "lrc" -> LyricsCopyFormat.LRC
            "elrc" -> LyricsCopyFormat.ENHANCED_LRC
            "ttml" -> LyricsCopyFormat.TTML
            else -> invalid("歌词格式可选 text、lrc、elrc 或 ttml。")
        }
        val lines = playback.getLyricsLines()
        val output = format?.encode(exportLyrics(lines).lines) ?: plainLyrics(lines)
        return output.ifBlank { throw CliFailure("当前歌曲没有歌词。") }
    }
}

private class CliWindows {
    fun show(visible: Boolean) = PlaybackWindow.show(visible)

    fun lyrics(argument: String) {
        val enabled = when (argument.lowercase()) {
            "on", "开", "1" -> true
            "off", "关", "0" -> false
            "", "toggle" -> !PlaybackWindow.desktopLyrics()
            else -> invalid("请指定 on、off 或 toggle。")
        }
        PlaybackWindow.setLyrics(enabled)
    }
}
