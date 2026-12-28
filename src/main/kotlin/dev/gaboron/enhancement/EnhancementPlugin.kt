@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement

import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.SpwPlugin
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import dev.gaboron.enhancement.audio.AudioFormats
import dev.gaboron.enhancement.audio.AudioImport
import dev.gaboron.enhancement.audio.AutomaticBalance
import dev.gaboron.enhancement.audio.BalanceLevel
import dev.gaboron.enhancement.cli.CliControl
import dev.gaboron.enhancement.cli.CliSetup
import dev.gaboron.enhancement.library.AlphabetIndex
import dev.gaboron.enhancement.library.StartupLibraryRefresh
import dev.gaboron.enhancement.player.AutoCenterCover
import dev.gaboron.enhancement.player.DeviceVolumeMemory
import dev.gaboron.enhancement.player.LyricsCopyMenu
import dev.gaboron.enhancement.player.PlaybackPositionMemory
import dev.gaboron.enhancement.player.PlayerBarGap
import dev.gaboron.enhancement.player.PlayerBarText
import dev.gaboron.enhancement.player.PlayerBarTextMode
import dev.gaboron.enhancement.player.SeekPreviewLyrics
import dev.gaboron.enhancement.player.ShuffleQueue
import dev.gaboron.enhancement.player.SmoothProgress
import dev.gaboron.enhancement.player.VolumeDevicePicker
import dev.gaboron.enhancement.power.PlayerKeepAwake
import dev.gaboron.enhancement.shortcuts.ExtraShortcuts
import dev.gaboron.enhancement.sidebar.SidebarEnhancements
import dev.gaboron.enhancement.smtc.SmtcFix
import dev.gaboron.enhancement.smtc.SmtcLyrics
import dev.gaboron.enhancement.updates.PluginUpdatePrompt
import dev.gaboron.enhancement.windows.WindowsOpenWith
import dev.gaboron.enhancement.windows.WindowsStartup
import java.util.function.Consumer

class EnhancementPlugin(context: PluginContext) : SpwPlugin(context) {
    private var settings: ConfigManager? = null
    private var balance: AutomaticBalance? = null
    private var audio: AudioImport? = null
    private var positionMemory: PlaybackPositionMemory? = null
    private var volumeMemory: DeviceVolumeMemory? = null
    private var alphabetIndex: AlphabetIndex? = null
    private var playerBar: PlayerBarGap? = null
    private var playerBarText: PlayerBarText? = null
    private var shuffleQueue: ShuffleQueue? = null
    private var smoothProgress: SmoothProgress? = null
    private var seekPreviewLyrics: SeekPreviewLyrics? = null
    private var volumeDevices: VolumeDevicePicker? = null
    private var lyricsCopy: LyricsCopyMenu? = null
    private var keepAwake: PlayerKeepAwake? = null
    private var sidebar: SidebarEnhancements? = null
    private var pluginUpdates: PluginUpdatePrompt? = null
    private val smtc = SmtcFix(context)
    private var smtcLyrics: SmtcLyrics? = null
    private val startup = WindowsStartup(context)
    private val openWith = WindowsOpenWith(context)
    private val autoCenterCover = AutoCenterCover(::warn)
    private val shortcuts = ExtraShortcuts(::warn)
    private val cli = CliControl(::warn)
    private val libraryRefresh = StartupLibraryRefresh(::warn)
    private val listener = Consumer<ConfigHelper> { if (it.reload()) applySettings(it) }

    @Synchronized
    override fun start() {
        if (settings != null) return
        val manager = WorkshopApi.manager.createConfigManager()
        settings = manager
        try {
            manager.addConfigChangeListener(CONFIG_FILE, listener)
            applySettings(manager.getConfig(CONFIG_FILE), starting = true)
            CliSetup.start(pluginContext)
        } catch (failure: Throwable) {
            runCatching(::stop).onFailure(failure::addSuppressed)
            throw failure
        }
    }

    @Synchronized
    private fun applySettings(config: ConfigHelper, starting: Boolean = false) {
        val manager = settings ?: return
        shortcuts.configure(config.get("extra_shortcuts", false), starting)
        cli.configure(config.get("cli_control", false))
        libraryRefresh.configure(config.get("refresh_library_on_startup", false), starting)
        configurePositionMemory(manager, config.get("remember_playback_position", false), starting)
        configureVolumeMemory(manager, config.get("remember_device_volume", false))
        smtc.configure(config.get("smtc_identity", false))
        autoCenterCover.configure(config.get("center_cover_without_lyrics", false))
        val formats = AudioFormats(config.get("extra_audio", false), config.get("audio_containers", false))
        val showAlphabetIndex = config.get("alphabet_index", false)
        val compact = config.get("compact_sidebar", false)
        val lineIcons = config.get("sidebar_line_icons", false)
        val rightGap = config.get("player_bar_right_gap", false)
        val showBarProgress = config.get("player_bar_progress", false)
        val showBarLyrics = config.get("player_bar_lyrics", false)
        val shuffle = config.get("show_shuffle_order", false)
        val smooth = config.get("smooth_progress", false)
        val seekLyrics = config.get("seek_preview_lyrics", false)
        val showDevices = config.get("volume_output_devices", false)
        val textMode = PlayerBarTextMode.select(
            marquee = config.get("player_bar_marquee", false),
            expand = config.get("player_bar_expand", false)
        )
        val copyFormats = config.get("lyrics_copy_formats", false)
        val showSmtcLyrics = config.get("smtc_lyrics", false)
        val awake = config.get("player_keep_awake", false)
        val checkUpdates = pluginContext.spwChannel == Channel.MS && config.get("check_plugin_updates", false)
        val level = BalanceLevel.parse(config.get("automatic_balance", "off"))
        val needsHook = level != null || showAlphabetIndex || compact || lineIcons || rightGap || showBarProgress ||
            shuffle || smooth || seekLyrics || showBarLyrics || textMode != PlayerBarTextMode.Native || showDevices || copyFormats || showSmtcLyrics ||
            awake || checkUpdates || formats.extensions.isNotEmpty()
        val canHook = !needsHook || WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)
        configureBalance(if (canHook) level else null)
        configureSmtcLyrics(showSmtcLyrics && canHook)
        configurePluginUpdates(checkUpdates && canHook)
        if (canHook) configureAudio(formats) else removeAudio()
        startup.configure(config.get("windows_startup", false), config.get("startup_skip_steam", false))
        val offerPlayer = config.get("windows_open_with", false)
        openWith.configure(if (offerPlayer) WindowsOpenWith.extensions(audio?.formats) else emptySet())
        if (!canHook) {
            removeAlphabetIndex()
            removeLyricsCopy()
            removeKeepAwake()
            removePlayerBar()
            removePlayerBarText()
            removeShuffleQueue()
            removeSmoothProgress()
            removeSeekPreviewLyrics()
            removeVolumeDevices()
            removeSidebar()
            warn("请授予 Salt Enhancement 的 Hook 权限，然后重新启用插件。")
            return
        }
        configureKeepAwake(awake)
        configureAlphabetIndex(showAlphabetIndex)
        configurePlayerBar(rightGap, showBarProgress, textMode == PlayerBarTextMode.Marquee)
        configurePlayerBarText(textMode, showBarLyrics)
        configureShuffleQueue(shuffle)
        configureSmoothProgress(smooth)
        configureSeekPreviewLyrics(seekLyrics)
        configureVolumeDevices(showDevices)
        configureLyricsCopy(copyFormats)
        configureSidebar(compact, lineIcons, starting)
    }

    private fun configureSmtcLyrics(enabled: Boolean) {
        if (!enabled) {
            smtcLyrics?.close()
            smtcLyrics = null
            return
        }
        if (smtcLyrics != null) return
        try {
            smtcLyrics = SmtcLyrics(::warn)
        } catch (failure: Exception) {
            reportUnavailable("SMTC 歌词", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("SMTC 歌词", failure)
        }
    }

    private fun configurePluginUpdates(enabled: Boolean) {
        if (!enabled) {
            pluginUpdates?.close()
            pluginUpdates = null
            return
        }
        if (pluginUpdates != null) return
        try {
            pluginUpdates = PluginUpdatePrompt(::warn).apply { show() }
        } catch (failure: Exception) {
            reportUnavailable("插件更新提醒", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("插件更新提醒", failure)
        }
    }

    private fun configurePositionMemory(manager: ConfigManager, enabled: Boolean, starting: Boolean) {
        if (!enabled) {
            positionMemory?.forget()
            positionMemory = null
            return
        }
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)) {
            positionMemory?.close()
            positionMemory = null
            warn("请为 Salt Enhancement 授予「允许读取曲库」权限，再重新启用插件以记住播放位置。")
            return
        }
        if (positionMemory != null) return
        try {
            positionMemory = PlaybackPositionMemory(manager.getConfig("playback-position.json"), starting, ::warn)
        } catch (failure: Exception) {
            reportUnavailable("播放位置记忆", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("播放位置记忆", failure)
        }
    }

    private fun configureVolumeMemory(manager: ConfigManager, enabled: Boolean) {
        if (!enabled) {
            volumeMemory?.close()
            volumeMemory = null
            return
        }
        if (volumeMemory != null) return
        try {
            volumeMemory = DeviceVolumeMemory(manager.getConfig("device-volumes.json"), ::warn)
        } catch (failure: Exception) {
            reportUnavailable("输出设备音量记忆", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("输出设备音量记忆", failure)
        }
    }

    private fun configureBalance(level: BalanceLevel?) {
        if (level == null) {
            balance?.close()
            balance = null
            return
        }
        try {
            val current = balance ?: AutomaticBalance().also { balance = it }
            current.configure(level)
        } catch (failure: Exception) {
            reportUnavailable("自动测量平衡增益", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("自动测量平衡增益", failure)
        }
    }

    private fun configureAudio(formats: AudioFormats) {
        if (formats.extensions.isEmpty()) {
            removeAudio()
            return
        }
        try {
            val current = audio ?: AudioImport().also { it.install(WorkshopApi.hookRegistrar) }
            current.formats = formats
            audio = current
        } catch (failure: Exception) {
            reportUnavailable("扩展音频格式", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("扩展音频格式", failure)
        }
    }

    private fun removeAudio() {
        audio?.close()
        audio = null
    }

    private fun configureAlphabetIndex(enabled: Boolean) {
        if (!enabled) return removeAlphabetIndex()
        if (alphabetIndex != null) return
        try {
            alphabetIndex = AlphabetIndex.resolve(WorkshopApi::class.java).also {
                it.install(WorkshopApi.hookRegistrar)
            }
        } catch (failure: Exception) {
            reportUnavailable("字母索引", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("字母索引", failure)
        }
    }

    private fun removeAlphabetIndex() {
        alphabetIndex?.close()
        alphabetIndex = null
    }

    private fun configurePlayerBar(clickToOpen: Boolean, showProgress: Boolean, marquee: Boolean) {
        if (!clickToOpen && !showProgress) {
            removePlayerBar()
            return
        }
        try {
            val current = playerBar ?: PlayerBarGap.resolve(WorkshopApi::class.java).also {
                it.install(WorkshopApi.hookRegistrar)
            }
            current.clickToOpen = clickToOpen
            current.showProgress = showProgress
            current.marquee = marquee
            playerBar = current
        } catch (failure: Exception) {
            reportUnavailable("播放条右侧区域", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("播放条右侧区域", failure)
        }
    }

    private fun removePlayerBar() {
        playerBar?.close()
        playerBar = null
    }

    private fun configurePlayerBarText(mode: PlayerBarTextMode, lyrics: Boolean) {
        if (mode == PlayerBarTextMode.Native && !lyrics) return removePlayerBarText()
        try {
            val current = playerBarText ?: PlayerBarText(mode).also { it.install(WorkshopApi.hookRegistrar) }
            current.mode = mode
            current.showLyrics = lyrics
            playerBarText = current
        } catch (failure: Exception) {
            reportUnavailable("迷你播放条歌曲信息", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("迷你播放条歌曲信息", failure)
        }
    }

    private fun removePlayerBarText() {
        playerBarText?.close()
        playerBarText = null
    }

    private fun configureShuffleQueue(enabled: Boolean) {
        if (!enabled) return removeShuffleQueue()
        if (shuffleQueue != null) return
        try {
            shuffleQueue = ShuffleQueue().also { it.install(WorkshopApi.hookRegistrar) }
        } catch (failure: Exception) {
            reportUnavailable("显示随机播放顺序", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("显示随机播放顺序", failure)
        }
    }

    private fun removeShuffleQueue() {
        shuffleQueue?.close()
        shuffleQueue = null
    }

    private fun configureSmoothProgress(enabled: Boolean) {
        if (!enabled) return removeSmoothProgress()
        if (smoothProgress != null) return
        try {
            smoothProgress = SmoothProgress().also { it.install(WorkshopApi.hookRegistrar) }
        } catch (failure: Exception) {
            reportUnavailable("进度条平滑移动", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("进度条平滑移动", failure)
        }
    }

    private fun removeSmoothProgress() {
        smoothProgress?.close()
        smoothProgress = null
    }

    private fun configureSeekPreviewLyrics(enabled: Boolean) {
        if (!enabled) return removeSeekPreviewLyrics()
        if (seekPreviewLyrics != null) return
        try {
            seekPreviewLyrics = SeekPreviewLyrics.resolve(WorkshopApi::class.java).also {
                it.install(WorkshopApi.hookRegistrar)
            }
        } catch (failure: Exception) {
            reportUnavailable("进度条预览歌词", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("进度条预览歌词", failure)
        }
    }

    private fun removeSeekPreviewLyrics() {
        seekPreviewLyrics?.close()
        seekPreviewLyrics = null
    }

    private fun configureVolumeDevices(enabled: Boolean) {
        if (!enabled) return removeVolumeDevices()
        if (volumeDevices != null) return
        try {
            volumeDevices = VolumeDevicePicker.resolve(WorkshopApi::class.java).also {
                it.install(WorkshopApi.hookRegistrar)
            }
        } catch (failure: Exception) {
            reportUnavailable("音量弹窗输出设备选择", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("音量弹窗输出设备选择", failure)
        }
    }

    private fun removeVolumeDevices() {
        volumeDevices?.close()
        volumeDevices = null
    }

    private fun configureLyricsCopy(enabled: Boolean) {
        if (!enabled) return removeLyricsCopy()
        if (lyricsCopy != null) return
        try {
            lyricsCopy = LyricsCopyMenu(::warn).also { it.install(WorkshopApi.hookRegistrar) }
        } catch (failure: Exception) {
            reportUnavailable("更多歌词复制格式", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("更多歌词复制格式", failure)
        }
    }

    private fun removeLyricsCopy() {
        lyricsCopy?.close()
        lyricsCopy = null
    }

    private fun configureKeepAwake(enabled: Boolean) {
        if (!enabled) return removeKeepAwake()
        if (keepAwake != null) return
        try {
            keepAwake = PlayerKeepAwake(::warn).also { it.install(WorkshopApi.hookRegistrar) }
        } catch (failure: Exception) {
            reportUnavailable("播放页常亮", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("播放页常亮", failure)
        }
    }

    private fun removeKeepAwake() {
        keepAwake?.close()
        keepAwake = null
    }

    private fun configureSidebar(compact: Boolean, lineIcons: Boolean, starting: Boolean) {
        if (!compact && !lineIcons) {
            removeSidebar()
            return
        }
        try {
            val current = sidebar ?: SidebarEnhancements(WorkshopApi.hookRegistrar).also { sidebar = it }
            current.configure(compact, lineIcons, starting)
        } catch (failure: Exception) {
            reportUnavailable("侧栏增强", failure)
        } catch (failure: LinkageError) {
            reportUnavailable("侧栏增强", failure)
        }
    }

    private fun reportUnavailable(feature: String, error: Throwable) {
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法启用$feature", error)
        warn("无法启用$feature，请检查插件与当前 SPW 版本是否兼容。")
    }

    private fun warn(message: String) = WorkshopApi.ui.toast(message, WorkshopApi.Ui.ToastType.Warning)

    private fun removeSidebar() {
        val previous = sidebar
        sidebar = null
        previous?.close()
    }

    override fun stop() = shutdown(updating = false)
    override fun update() = shutdown(updating = true)

    @Synchronized
    private fun shutdown(updating: Boolean) {
        val manager = settings
        settings = null
        try {
            manager?.removeConfigChangeListener(listener)
        } finally {
            CliSetup.stop(pluginContext)
            cli.close()
            libraryRefresh.close()
            configureSmtcLyrics(false)
            configurePluginUpdates(false)
            positionMemory?.close()
            positionMemory = null
            volumeMemory?.close()
            volumeMemory = null
            autoCenterCover.close()
            removeLyricsCopy()
            removeKeepAwake()
            shortcuts.close()
            startup.stop(updating)
            openWith.stop(updating)
            smtc.stop(updating)
            configureBalance(null)
            removeAudio()
            removeAlphabetIndex()
            removePlayerBar()
            removePlayerBarText()
            removeShuffleQueue()
            removeSmoothProgress()
            removeSeekPreviewLyrics()
            removeVolumeDevices()
            removeSidebar()
        }
    }

    override fun delete() {
        try {
            stop()
        } finally {
            startup.revoke()
            openWith.revoke()
            smtc.revoke()
        }
    }

    private companion object {
        const val CONFIG_FILE = "enhancement.json"
    }
}
