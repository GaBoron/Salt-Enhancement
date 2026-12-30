package dev.gaboron.enhancement.smtc

import com.sun.jna.WString
import dev.gaboron.enhancement.player.LyricTimeline
import dev.gaboron.enhancement.player.TimedLyricLine
import dev.gaboron.enhancement.ui.WorkshopUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.lang.reflect.Proxy
import java.net.JarURLConnection
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

// Exercise SPW's own JMTC queue and Windows implementation in the check JVM. Keep the
// last hop in memory so the test never adds a session to the user's media controls.
private class MediaCard {
    var title = "歌名"
    var artist = "甲/乙"
    var albumArtist = "群星"
    var updates = 0

    fun install() {
        val type = Class.forName("io.github.selemba1000.windows.SMTCAdapter")
        val source = type.getResource("SMTCAdapter.class")!!.openConnection() as JarURLConnection
        source.useCaches = false
        val constructor = source.jarFile.use { jar ->
            jar.entries().asSequence().map { it.name }
                .filter { it.startsWith("io/github/selemba1000/windows/") && it.endsWith(".class") }
                .map { type.classLoader.loadClass(it.removeSuffix(".class").replace('/', '.')) }
                .flatMap { it.declaredConstructors.asSequence() }
                .single { it.parameterTypes.toList() == listOf(type) }
        }
        check(constructor.trySetAccessible())
        val adapter = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (method.name) {
                "init" -> Unit
                "getMusicTitle" -> WString(title)
                "getMusicArtist" -> WString(artist)
                "getMusicAlbumArtist" -> WString(albumArtist)
                "setMusicTitle" -> title = args.single().toString()
                "setMusicArtist" -> artist = args.single().toString()
                "setMusicAlbumArtist" -> albumArtist = args.single().toString()
                "update" -> updates++
                else -> error("Unexpected SMTC call: ${method.name}")
            }
        }
        @Suppress("UNCHECKED_CAST")
        val session = managerField("jmtcRef") as AtomicReference<Any?>
        check(session.compareAndSet(null, constructor.newInstance(adapter)))
    }
}

private fun managerField(name: String) = mediaUpdate.declaringClass.getDeclaredField(name).run {
    check(trySetAccessible())
    get(null)
}

private fun checkSmtcLyricTimeline() {
    check(resolveSmtcLyric(LyricTimeline(emptyList()), 1_000, playing = true) == null)
    check(resolveSmtcLyric(LyricTimeline(listOf(TimedLyricLine(1_000, 4_000, "A"))), -1, playing = true) == null)
    check(resolveSmtcLyric(LyricTimeline(listOf(TimedLyricLine(1_000, 4_000, "A"))), 2_000, playing = false) == null)

    // Seamless transition, short gap (<= 0.5s), medium gap (1.5s), long gap (6.0s), outro.
    val timed = LyricTimeline(listOf(
        TimedLyricLine(2_000, 4_000, "IntroAfter"),
        TimedLyricLine(4_000, 6_000, "Seamless"),
        TimedLyricLine(6_300, 8_000, "ShortGap"),
        TimedLyricLine(9_500, 11_000, "MediumGap"),
        TimedLyricLine(11_000, 14_000, ""),
        TimedLyricLine(17_000, 19_000, "LongGap"),
    ))
    // Intro: stays on title until first line starts.
    check(resolveSmtcLyric(timed, 1_500, true) == null)
    check(resolveSmtcLyric(timed, 1_999, true) == null)
    check(resolveSmtcLyric(timed, 2_000, true) == "IntroAfter")
    check(resolveSmtcLyric(timed, 2_000, false) == null)
    // Seamless transition.
    check(resolveSmtcLyric(timed, 3_600, true) == "IntroAfter")
    check(resolveSmtcLyric(timed, 3_999, true) == "IntroAfter")
    check(resolveSmtcLyric(timed, 4_000, true) == "Seamless")
    // Short gap (0.3s): hold previous until next line actually starts.
    check(resolveSmtcLyric(timed, 5_999, true) == "Seamless")
    check(resolveSmtcLyric(timed, 6_000, true) == "Seamless")
    check(resolveSmtcLyric(timed, 6_299, true) == "Seamless")
    check(resolveSmtcLyric(timed, 6_300, true) == "ShortGap")
    // Medium gap (1.5s): hold previous for the full 1.5s until next line starts.
    check(resolveSmtcLyric(timed, 8_000, true) == "ShortGap")
    check(resolveSmtcLyric(timed, 9_499, true) == "ShortGap")
    check(resolveSmtcLyric(timed, 9_500, true) == "MediumGap")
    // Long gap (6.0s, with blank cue): hold 1.5s, fall back to title until next line starts.
    check(resolveSmtcLyric(timed, 11_000, true) == "MediumGap")
    check(resolveSmtcLyric(timed, 12_499, true) == "MediumGap")
    check(resolveSmtcLyric(timed, 12_500, true) == null)
    check(resolveSmtcLyric(timed, 16_999, true) == null)
    check(resolveSmtcLyric(timed, 17_000, true) == "LongGap")
    // Outro: hold 1.5s after last line ends, then fall back to title.
    check(resolveSmtcLyric(timed, 19_000, true) == "LongGap")
    check(resolveSmtcLyric(timed, 20_499, true) == "LongGap")
    check(resolveSmtcLyric(timed, 20_500, true) == null)

    // Start-only lines (endTime <= startTime): 5s hold, or blank cue + 1.5s capped at 5s.
    val startOnly = LyricTimeline(listOf(
        TimedLyricLine(1_000, 1_000, "First"),
        TimedLyricLine(12_000, 12_000, "Second"),
        TimedLyricLine(14_000, 14_000, ""),
        TimedLyricLine(22_000, 22_000, "Last"),
    ))
    check(resolveSmtcLyric(startOnly, 999, true) == null)
    check(resolveSmtcLyric(startOnly, 1_000, true) == "First")
    check(resolveSmtcLyric(startOnly, 5_999, true) == "First")
    check(resolveSmtcLyric(startOnly, 6_000, true) == null)
    check(resolveSmtcLyric(startOnly, 11_999, true) == null)
    check(resolveSmtcLyric(startOnly, 12_000, true) == "Second")
    check(resolveSmtcLyric(startOnly, 13_999, true) == "Second")
    check(resolveSmtcLyric(startOnly, 15_499, true) == "Second")
    check(resolveSmtcLyric(startOnly, 15_500, true) == null)
    check(resolveSmtcLyric(startOnly, 21_999, true) == null)
    check(resolveSmtcLyric(startOnly, 22_000, true) == "Last")
    check(resolveSmtcLyric(startOnly, 26_999, true) == "Last")
    check(resolveSmtcLyric(startOnly, 27_000, true) == null)

    // Overlapping lines: keep the longer-running line active and in post-line hold.
    val overlap = LyricTimeline(listOf(
        TimedLyricLine(1_000, 8_000, "Main"),
        TimedLyricLine(4_000, 6_000, "Echo"),
    ))
    check(resolveSmtcLyric(overlap, 5_000, true) == "Echo")
    check(resolveSmtcLyric(overlap, 7_000, true) == "Main")
    check(resolveSmtcLyric(overlap, 9_000, true) == "Main")
    check(resolveSmtcLyric(overlap, 9_500, true) == null)

    val ties = LyricTimeline(listOf(
        TimedLyricLine(0, 12_000, "Main"),
        TimedLyricLine(8_000, 8_000, "Lead"),
        TimedLyricLine(8_000, 8_000, "Harmony"),
        TimedLyricLine(9_000, 9_000, ""),
        TimedLyricLine(11_000, 12_000, "First"),
        TimedLyricLine(11_000, 12_000, "Second"),
    ))
    check(resolveSmtcLyric(ties, 12_500, true) == "First")
    check(resolveSmtcLyric(ties, 9_000, true) == "Main")
    check(resolveSmtcLyric(ties, 8_999, true) == "Lead")
}

internal fun checkSmtcLyrics() = runBlocking(Dispatchers.Main) {
    checkSmtcLyricTimeline()
    WorkshopUi.checkMethods(mediaUpdate)
    val card = MediaCard().apply { install() }
    val executor = managerField("executor") as ExecutorService
    val item = Class.forName("com.xuncorp.pisces.PiscesMediaItem").constructors.single()
    fun song(id: String) = item.newInstance(id, card.title, card.artist, "", "", "")
    fun row(start: Long, end: Long, text: String) = dev.gaboron.enhancement.ui.TestLyricsHost.line(start, end, text)
    fun lyrics(id: String, vararg rows: Any) = dev.gaboron.enhancement.ui.TestLyricsHost.content(id, rows = rows.toList())
    val first = row(1_000, 2_000, " 第一句 🎶 ")
    val second = row(5_000, 6_000, "下一句")
    val startOnly = row(10_000, 10_000, "仅首行")
    val media = MutableStateFlow<Any?>(null)
    val documents = MutableStateFlow(lyrics("a", first, second, startOnly))
    val clock = MutableStateFlow(0L)
    val playing = MutableStateFlow(true)
    val warnings = mutableListOf<String>()
    var refresh: (() -> Unit)? = null
    fun enable() = SmtcLyrics(
        { warnings.add(it) },
        { media },
        { documents },
        { clock },
        { playing },
        onMetadata = {
            check(refresh == null)
            refresh = it
            AutoCloseable { refresh = null }
        }
    )
    suspend fun expect(title: String, artist: String, albumArtist: String = artist) {
        repeat(12) { yield() }
        executor.submit {}.get(3, TimeUnit.SECONDS)
        check(warnings.isEmpty()) { warnings }
        check(card.title == title && card.artist == artist) { "Got ${card.title} / ${card.artist}" }
        check(card.albumArtist == albumArtist) { "AlbumArtist was ${card.albumArtist}, expected $albumArtist" }
    }

    val feature = enable()
    expect("歌名", "甲/乙", "群星")
    media.value = song("a")
    expect("歌名", "甲/乙", "群星")
    check(card.updates == 0)
    // Before first line starts, stay on song title.
    clock.value = 999L
    expect("歌名", "甲/乙", "群星")
    check(card.updates == 0)
    // First line starts on time.
    clock.value = 1_000L
    expect("第一句 🎶", "歌名 - 甲/乙")
    refresh!!()
    expect("第一句 🎶", "歌名 - 甲/乙")
    check(card.updates == 1)
    // Post-line 1.5s hold after first line ends at 2000ms.
    clock.value = 3_499L
    expect("第一句 🎶", "歌名 - 甲/乙")
    check(card.updates == 1)
    // Gap beyond 1.5s falls back to song title until second line starts.
    clock.value = 3_500L
    expect("歌名", "甲/乙", "群星")
    clock.value = 4_999L
    expect("歌名", "甲/乙", "群星")
    clock.value = 5_000L
    expect("下一句", "歌名 - 甲/乙")
    // Pausing immediately restores song title; resuming restores lyric.
    playing.value = false
    expect("歌名", "甲/乙", "群星")
    playing.value = true
    expect("下一句", "歌名 - 甲/乙")
    // Start-only line holds for 5s then restores title.
    clock.value = 14_999L
    expect("仅首行", "歌名 - 甲/乙")
    clock.value = 15_000L
    expect("歌名", "甲/乙", "群星")

    clock.value = 1_500L
    expect("第一句 🎶", "歌名 - 甲/乙")
    // The cover was loaded after the first line and SPW republished its own metadata.
    card.title = "歌名"
    card.artist = "丙"
    card.albumArtist = "丙"
    refresh!!()
    expect("第一句 🎶", "歌名 - 丙")
    playing.value = false
    expect("歌名", "丙")
    playing.value = true
    clock.value = 5_500L
    expect("下一句", "歌名 - 丙")
    card.title = "歌名"
    card.artist = ""
    card.albumArtist = ""
    media.value = song("b")
    expect("歌名", "")
    documents.value = lyrics("b", first)
    expect("歌名", "")
    clock.value = 1_000L
    expect("第一句 🎶", "歌名")
    card.title = "歌名"
    card.artist = ""
    card.albumArtist = "独唱"
    refresh!!()
    expect("第一句 🎶", "歌名 - 独唱")
    media.value = item.newInstance("c", "新歌", "丁", "", "", "")
    documents.value = lyrics("c", second)
    clock.value = 5_000L
    // Lyrics can arrive before the native card changes to the new song.
    expect("歌名", "", "独唱")
    card.title = "新歌"
    card.artist = "丁"
    card.albumArtist = "合辑"
    refresh!!()
    expect("下一句", "新歌 - 丁")
    documents.value = lyrics("c")
    expect("新歌", "丁", "合辑")
    documents.value = lyrics("c", second)
    expect("下一句", "新歌 - 丁")
    feature.close()
    expect("新歌", "丁", "合辑")
    check(refresh == null)
    val resumed = enable()
    expect("下一句", "新歌 - 丁")
    media.value = null
    expect("新歌", "丁", "合辑")
    media.value = song("c")
    expect("下一句", "新歌 - 丁")
    card.title = "下一首"
    card.artist = "丁"
    card.albumArtist = "丁"
    resumed.close()
    expect("下一首", "丁")
    println("SMTC lyric timeline, pause fallback, metadata refresh, stale lyrics and restoration passed")
}
