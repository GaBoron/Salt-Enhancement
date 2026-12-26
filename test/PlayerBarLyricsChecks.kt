@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.clearTextSubstitution
import androidx.compose.ui.semantics.isShowingTextSubstitution
import androidx.compose.ui.semantics.setTextSubstitution
import androidx.compose.ui.semantics.showTextSubstitution
import androidx.compose.ui.semantics.textSubstitution
import androidx.compose.ui.text.AnnotatedString
import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.ui.TestPluginSettings
import dev.gaboron.enhancement.ui.TestUiRegistrar
import kotlinx.coroutines.flow.MutableStateFlow

private fun checkSubstitutionRecovery() {
    val substitution = BarTextSubstitution()
    var stored: AnnotatedString? = null
    var visible = false
    var ready = false
    fun config() = SemanticsConfiguration().apply {
        stored?.let { textSubstitution = it }
        isShowingTextSubstitution = visible
        setTextSubstitution {
            stored = it
            true
        }
        showTextSubstitution {
            visible = ready && it
            ready
        }
        clearTextSubstitution {
            stored = null
            visible = false
            true
        }
    }
    substitution.show(config(), "line")
    check(!visible && stored?.text == "line")
    ready = true
    substitution.show(config(), "line")
    check(visible)
    visible = false
    substitution.show(config(), "line")
    check(visible)
    substitution.show(config(), null)
    check(stored == null && !visible)
    ready = false
    substitution.show(config(), "line")
    substitution.show(config(), null)
    check(stored == null)
    stored = AnnotatedString("external")
    substitution.show(config(), "line")
    substitution.show(config(), null)
    check(stored?.text == "external")
}

internal fun checkBarLyricsSetting() {
    checkSubstitutionRecovery()
    val menu = playerBarMenu(WorkshopApi::class.java)
    val hooks = TestUiRegistrar(emptySet(), setOf(menu))
    val settings = TestPluginSettings(hooks)
    WorkshopApi.instance = settings
    val plugin = EnhancementPlugin(PluginContext("test.bar", "1", ".", "1.20.0", Channel.Steam))
    plugin.start()
    try {
        check(hooks.registered.isEmpty())
        settings.change("player_bar_lyrics" to true)
        val installed = hooks.registered.getValue(menu)
        check(settings.permissionChecks > 0)
        settings.change("player_bar_lyrics" to true, "player_bar_marquee" to true)
        check(hooks.registered[menu] === installed)
        settings.change("player_bar_expand" to true)
        check(hooks.registered[menu] === installed)
        settings.change()
        check(hooks.registered.isEmpty())
        settings.change("player_bar_lyrics" to true)
        check(hooks.registered.keys == setOf(menu))
    } finally {
        plugin.stop()
    }
    check(hooks.registered.isEmpty())
}

internal suspend fun checkPlayerBarLyrics(
    text: PlayerBarText,
    documents: MutableStateFlow<Any?>,
    expanded: (Boolean) -> Unit,
    frame: () -> Labels,
    retry: suspend (Labels, Labels) -> Unit,
    hover: suspend (Labels) -> Unit,
    checkExpandedLine: (shorten: () -> Unit) -> Unit,
    render: () -> Labels
) {
    fun row(time: Long, text: String) = dev.gaboron.enhancement.ui.TestLyricsHost.line(time, time + 1000, text)
    val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    val emit = monitor.methods.single { it.name.substringBefore('$') == "updateLyricsLine" }
    val clock = monitor.methods.single { it.name.substringBefore('$') == "updateLyricsTime" }
    val instance = monitor.getField("INSTANCE").get(null)
    fun active(value: Any?, time: Long = 0) {
        emit.invoke(instance, value)
        clock.invoke(instance, time)
    }
    fun publish(id: String, vararg rows: Any) {
        documents.value = dev.gaboron.enhancement.ui.TestLyricsHost.content(id, rows = rows.toList())
    }

    // Use SPW's unmodified renders as the reference for both lines, including
    // the expanded player's title and seek bar. Compare the actual painted pixels.
    suspend fun original(title: String, artist: String): Labels {
        loadTrack(title, artist)
        return render()
    }
    val firstDisplay = original("第一句", "歌名 - 歌手")
    val secondDisplay = original("下一句", "歌名 - 歌手")
    val newSong = original("新歌", "乙")
    val newDisplay = original("下一句", "新歌 - 乙")
    val noArtist = original("下一句", "新歌")
    val normal = original("歌名", "歌手")
    check(normal.title != firstDisplay.title && normal.artist != firstDisplay.artist)
    expanded(true)
    val player = render()
    expanded(false)
    check(render() == normal)

    val first = row(1000, "  第一句  ")
    val second = row(2000, "下一句")
    val blank = row(3000, " ")
    active(null)
    text.showLyrics = true
    publish("test", first, second, blank)
    check(render() == normal)
    active(first, 1000)
    check(render() == firstDisplay) { "Lyric and title - artist were not both drawn" }
    check(PlayerLyrics.title(PlayerLyrics.media().value!!) == "歌名")
    active(second, 2000)
    val transition = List(20) { frame() }
    check(transition.first() == firstDisplay && transition.last() == secondDisplay)
    check(transition.all { it.artist == firstDisplay.artist && it.title.isNotEmpty() })
    check(transition.map { it.title }.distinct().size >= 8) { "Lyric changed without a smooth transition" }
    retry(normal, secondDisplay)
    hover(secondDisplay)
    val later = row(5000, "下一句")
    publish("test", first, blank, later)
    active(null, 2500)
    check(render() == firstDisplay) { "Seeking into a gap lost the preceding lyric" }
    active(blank, 3000)
    check(render() == firstDisplay)
    active(null, 4999)
    check(render() == firstDisplay)
    active(later, 5000)
    val acrossGap = List(20) { frame() }
    check(acrossGap.first() == firstDisplay && acrossGap.last() == secondDisplay)
    check(acrossGap.all { it.artist == firstDisplay.artist && it.title.isNotEmpty() })
    check(acrossGap.map { it.title }.distinct().size >= 8)
    active(null, 6000)
    check(render() == normal)
    active(null, 999)
    check(render() == normal)
    publish("test", first, second, blank)
    active(first, 1000)
    repeat(4) { frame() }
    active(second, 2000)
    repeat(3) { frame() }
    active(first, 1000)
    check(render() == firstDisplay) { "Rapid seeking left the wrong lyric visible" }
    active(second, 2000)
    repeat(5) { frame() }
    expanded(true)
    check(render() == player) { "Expanded player differed from the original" }
    check(documents.subscriptionCount.value == 0)
    active(first, 1000)
    expanded(false)
    check(render() == firstDisplay) { "Missed lyric change while expanded" }
    active(blank, 3000)
    check(render() == normal)
    active(second, 2000)
    publish("test", first)
    check(render() == normal) { "Old lyric survived a reload" }
    active(first, 1000)
    check(render() == firstDisplay)
    loadTrack("新歌", "乙", id = "new")
    check(render() == newSong)
    publish("new", second)
    check(render() == newSong) { "Stale line shown on another song" }
    active(second, 2000)
    check(render() == newDisplay)
    val longLine = row(4000, "长短句之间平滑切换，较长的歌词仍然可以完整滚动")
    publish("new", second, longLine)
    text.mode = PlayerBarTextMode.Marquee
    check(render() == newDisplay)
    active(longLine, 4000)
    val longDisplay = render()
    check(render().title != longDisplay.title) { "Long lyric did not scroll" }
    active(second, 2000)
    val returning = List(20) { frame() }
    // A marquee uses a mutable child layer. Replaying that layer after changing
    // its text would show two copies of the short line on the first frame.
    check(returning.first().title.size > newDisplay.title.size * 2) { "Outgoing marquee was lost or clipped" }
    check(returning.all { it.title.isNotEmpty() && it.artist == newDisplay.artist })
    check(returning.last() == newDisplay)
    text.mode = PlayerBarTextMode.Expand
    check(render() == newDisplay)
    active(longLine, 4000)
    render()
    checkExpandedLine { active(second, 2000) }
    check(render() == newDisplay)
    active(longLine, 4000)
    repeat(5) { frame() }
    text.showLyrics = false
    check(render() == newSong)
    active(second, 2000)
    text.showLyrics = true
    check(render() == newDisplay)
    loadTrack("新歌", "", id = "new")
    check(render() == noArtist)
    loadTrack("新歌", "乙", id = "new")
    text.mode = PlayerBarTextMode.Native
    check(render() == newDisplay)
    loadTrack(null)
    render()
    check(documents.subscriptionCount.value == 0)
    loadTrack("新歌", "乙", id = "new")
    check(render() == newDisplay) { "Labels lost after the queue was cleared" }
    text.showLyrics = false
    check(render() == newSong)
    check(documents.subscriptionCount.value == 0)
    active(null)
    println("Native bar lyric changes, expanded player, reload, track switch and disable passed")
}
