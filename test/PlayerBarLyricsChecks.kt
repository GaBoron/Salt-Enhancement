@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.ui.TestPluginSettings
import dev.gaboron.enhancement.ui.TestUiRegistrar
import kotlinx.coroutines.flow.MutableStateFlow
import java.lang.reflect.ParameterizedType

internal fun checkBarLyricsSetting() {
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
    checkExpandedLine: (shorten: () -> Unit) -> Unit,
    render: () -> Labels
) {
    val content = Class.forName("com.xuncorp.voxzen.service.PlaybackLyricsContent").constructors.single()
    val document = content.parameterTypes[1].getConstructor(String::class.java, List::class.java)
    fun element(type: java.lang.reflect.Type) = (type as ParameterizedType).actualTypeArguments.single() as Class<*>
    val line = element(document.genericParameterTypes[1]).constructors.single()
    val cell = element(line.genericParameterTypes[2]).constructors.single()
    fun row(time: Long, text: String) = line.newInstance(
        time, time + 1000, listOf(cell.newInstance(time, time + 1000, text)), "译文"
    )
    val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    val emit = monitor.methods.single { it.name.substringBefore('$') == "updateLyricsLine" }
    fun active(value: Any?) { emit.invoke(monitor.getField("INSTANCE").get(null), value) }
    fun publish(id: String, vararg rows: Any) {
        documents.value = content.newInstance(id, document.newInstance("", rows.toList()))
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
    text.showLyrics = true
    publish("test", first, second, blank)
    check(render() == normal)
    active(first)
    check(render() == firstDisplay) { "Lyric and title - artist were not both drawn" }
    check(PlayerLyrics.title(PlayerLyrics.media().value!!) == "歌名")
    active(second)
    val transition = List(20) { frame() }
    check(transition.first() == firstDisplay && transition.last() == secondDisplay)
    check(transition.all { it.artist == firstDisplay.artist && it.title.isNotEmpty() })
    check(transition.map { it.title }.distinct().size >= 8) { "Lyric changed without a smooth transition" }
    active(first)
    repeat(4) { frame() }
    active(second)
    repeat(3) { frame() }
    active(first)
    check(render() == firstDisplay) { "Rapid seeking left the wrong lyric visible" }
    active(second)
    repeat(5) { frame() }
    expanded(true)
    check(render() == player) { "Expanded player differed from the original" }
    check(documents.subscriptionCount.value == 0)
    active(first)
    expanded(false)
    check(render() == firstDisplay) { "Missed lyric change while expanded" }
    active(blank)
    check(render() == normal)
    active(second)
    publish("test", first)
    check(render() == normal) { "Old lyric survived a reload" }
    active(first)
    check(render() == firstDisplay)
    loadTrack("新歌", "乙", id = "new")
    check(render() == newSong)
    publish("new", second)
    check(render() == newSong) { "Stale line shown on another song" }
    active(second)
    check(render() == newDisplay)
    val longLine = row(4000, "长短句之间平滑切换，较长的歌词仍然可以完整滚动")
    publish("new", second, longLine)
    text.mode = PlayerBarTextMode.Marquee
    check(render() == newDisplay)
    active(longLine)
    val longDisplay = render()
    check(render().title != longDisplay.title) { "Long lyric did not scroll" }
    active(second)
    val returning = List(20) { frame() }
    // A marquee uses a mutable child layer. Replaying that layer after changing
    // its text would show two copies of the short line on the first frame.
    check(returning.first().title.size > newDisplay.title.size * 2) { "Outgoing marquee was lost or clipped" }
    check(returning.all { it.title.isNotEmpty() && it.artist == newDisplay.artist })
    check(returning.last() == newDisplay)
    text.mode = PlayerBarTextMode.Expand
    check(render() == newDisplay)
    active(longLine)
    render()
    checkExpandedLine { active(second) }
    check(render() == newDisplay)
    text.showLyrics = false
    check(render() == newSong)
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
