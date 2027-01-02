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
import dev.gaboron.enhancement.library.PinyinSearch
import dev.gaboron.enhancement.library.StartupLibraryRefresh
import dev.gaboron.enhancement.library.TrackHoverQueueActions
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
    private var playerBar: PlayerBarGap? = null
    private var playerBarText: PlayerBarText? = null
    private var sidebar: SidebarEnhancements? = null
    private val smtc = SmtcFix(context)
    private val startup = WindowsStartup(context)
    private val openWith = WindowsOpenWith(context)
    private val autoCenterCover = AutoCenterCover(::warn)
    private val shortcuts = ExtraShortcuts(::warn)
    private val cli = CliControl(::warn)
    private val libraryRefresh = StartupLibraryRefresh(::warn)
    private val smtcLyrics = FeatureSwitch("SMTC 歌词") {
        SmtcLyrics(::warn)
    }
    private val pluginUpdates = FeatureSwitch("插件更新提醒") {
        PluginUpdatePrompt(::warn).apply { show() }
    }
    private val alphabetIndex = FeatureSwitch("字母索引") {
        AlphabetIndex.resolve(WorkshopApi::class.java).also { it.install(WorkshopApi.hookRegistrar) }
    }
    private val pinyinSearch = FeatureSwitch("拼音搜索") {
        PinyinSearch.resolve(WorkshopApi::class.java).also { it.install(WorkshopApi.hookRegistrar) }
    }
    private val trackHoverQueue = FeatureSwitch("歌曲列表悬停快捷加队") {
        TrackHoverQueueActions.resolve(WorkshopApi::class.java, ::warn).also { it.install(WorkshopApi.hookRegistrar) }
    }
    private val shuffleQueue = FeatureSwitch("显示随机播放顺序") {
        ShuffleQueue().also { it.install(WorkshopApi.hookRegistrar) }
    }
    private val smoothProgress = FeatureSwitch("进度条平滑移动") {
        SmoothProgress().also { it.install(WorkshopApi.hookRegistrar) }
    }
    private val seekPreviewLyrics = FeatureSwitch("进度条预览歌词") {
        SeekPreviewLyrics.resolve(WorkshopApi::class.java).also { it.install(WorkshopApi.hookRegistrar) }
    }
    private val volumeDevices = FeatureSwitch("音量弹窗输出设备选择") {
        VolumeDevicePicker.resolve(WorkshopApi::class.java).also { it.install(WorkshopApi.hookRegistrar) }
    }
    private val lyricsCopy = FeatureSwitch("更多歌词复制格式") {
        LyricsCopyMenu(::warn).also { it.install(WorkshopApi.hookRegistrar) }
    }
    private val keepAwake = FeatureSwitch("播放页常亮") {
        PlayerKeepAwake(::warn).also { it.install(WorkshopApi.hookRegistrar) }
    }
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

        // Query permission only for requested hooks and share the result for this reload.
        val permission = lazy(LazyThreadSafetyMode.NONE) {
            WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)
        }
        fun hookEnabled(key: String) = config.get(key, false) && permission.value

        val level = BalanceLevel.parse(config.get("automatic_balance", "off"))
        configureBalance(level?.takeIf { permission.value })
        smtcLyrics.configure(hookEnabled("smtc_lyrics"))
        pluginUpdates.configure(pluginContext.spwChannel == Channel.MS && hookEnabled("check_plugin_updates"))
        configureAudio(AudioFormats(hookEnabled("extra_audio"), hookEnabled("audio_containers")))
        startup.configure(config.get("windows_startup", false), config.get("startup_skip_steam", false))
        val offerPlayer = config.get("windows_open_with", false)
        openWith.configure(if (offerPlayer) WindowsOpenWith.extensions(audio?.formats) else emptySet())

        keepAwake.configure(hookEnabled("player_keep_awake"))
        alphabetIndex.configure(hookEnabled("alphabet_index"))
        pinyinSearch.configure(hookEnabled("pinyin_search"))
        trackHoverQueue.configure(hookEnabled("track_hover_queue_actions"))
        val textMode = PlayerBarTextMode.select(
            marquee = hookEnabled("player_bar_marquee"),
            expand = hookEnabled("player_bar_expand")
        )
        configurePlayerBar(
            hookEnabled("player_bar_right_gap"),
            hookEnabled("player_bar_progress"),
            textMode == PlayerBarTextMode.Marquee
        )
        configurePlayerBarText(textMode)
        shuffleQueue.configure(hookEnabled("show_shuffle_order"))
        smoothProgress.configure(hookEnabled("smooth_progress"))
        seekPreviewLyrics.configure(hookEnabled("seek_preview_lyrics"))
        volumeDevices.configure(hookEnabled("volume_output_devices"))
        lyricsCopy.configure(hookEnabled("lyrics_copy_formats"))
        configureSidebar(hookEnabled("compact_sidebar"), hookEnabled("sidebar_line_icons"), starting)
        if (permission.isInitialized() && !permission.value) {
            warn("请授予 Salt Enhancement 的 Hook 权限，然后重新启用插件。")
        }
    }

    private inner class FeatureSwitch(
        private val name: String,
        private val start: () -> AutoCloseable
    ) : AutoCloseable {
        private var active: AutoCloseable? = null

        fun configure(enabled: Boolean) {
            if (!enabled) return close()
            if (active == null) tryEnable(name) { active = start() }
        }

        override fun close() {
            active?.close()
            active = null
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
        tryEnable("播放位置记忆") {
            positionMemory = PlaybackPositionMemory(manager.getConfig("playback-position.json"), starting, ::warn)
        }
    }

    private fun configureVolumeMemory(manager: ConfigManager, enabled: Boolean) {
        if (!enabled) {
            volumeMemory?.close()
            volumeMemory = null
            return
        }
        if (volumeMemory != null) return
        tryEnable("输出设备音量记忆") {
            volumeMemory = DeviceVolumeMemory(manager.getConfig("device-volumes.json"), ::warn)
        }
    }

    private fun configureBalance(level: BalanceLevel?) {
        if (level == null) {
            balance?.close()
            balance = null
            return
        }
        tryEnable("自动测量平衡增益") {
            val current = balance ?: AutomaticBalance().also { balance = it }
            current.configure(level)
        }
    }

    private fun configureAudio(formats: AudioFormats) {
        if (formats.extensions.isEmpty()) {
            removeAudio()
            return
        }
        tryEnable("扩展音频格式") {
            val current = audio ?: AudioImport().also { it.install(WorkshopApi.hookRegistrar) }
            current.formats = formats
            audio = current
        }
    }

    private fun removeAudio() {
        audio?.close()
        audio = null
    }

    private fun configurePlayerBar(clickToOpen: Boolean, showProgress: Boolean, marquee: Boolean) {
        if (!clickToOpen && !showProgress) {
            removePlayerBar()
            return
        }
        tryEnable("播放条右侧区域") {
            val current = playerBar ?: PlayerBarGap.resolve(WorkshopApi::class.java).also {
                it.install(WorkshopApi.hookRegistrar)
            }
            current.clickToOpen = clickToOpen
            current.showProgress = showProgress
            current.marquee = marquee
            playerBar = current
        }
    }

    private fun removePlayerBar() {
        playerBar?.close()
        playerBar = null
    }

    private fun configurePlayerBarText(mode: PlayerBarTextMode) {
        if (mode == PlayerBarTextMode.Native) return removePlayerBarText()
        tryEnable("迷你播放条歌曲信息") {
            val current = playerBarText ?: PlayerBarText(mode).also { it.install(WorkshopApi.hookRegistrar) }
            current.mode = mode
            playerBarText = current
        }
    }

    private fun removePlayerBarText() {
        playerBarText?.close()
        playerBarText = null
    }

    private fun configureSidebar(compact: Boolean, lineIcons: Boolean, starting: Boolean) {
        if (!compact && !lineIcons) {
            removeSidebar()
            return
        }
        tryEnable("侧栏增强") {
            val current = sidebar ?: SidebarEnhancements(WorkshopApi.hookRegistrar).also { sidebar = it }
            current.configure(compact, lineIcons, starting)
        }
    }

    private inline fun tryEnable(feature: String, action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            reportUnavailable(feature, failure)
        } catch (failure: LinkageError) {
            reportUnavailable(feature, failure)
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
            smtcLyrics.close()
            pluginUpdates.close()
            positionMemory?.close()
            positionMemory = null
            volumeMemory?.close()
            volumeMemory = null
            autoCenterCover.close()
            lyricsCopy.close()
            keepAwake.close()
            shortcuts.close()
            startup.stop(updating)
            openWith.stop(updating)
            smtc.stop(updating)
            configureBalance(null)
            removeAudio()
            alphabetIndex.close()
            pinyinSearch.close()
            trackHoverQueue.close()
            removePlayerBar()
            removePlayerBarText()
            shuffleQueue.close()
            smoothProgress.close()
            seekPreviewLyrics.close()
            volumeDevices.close()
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
