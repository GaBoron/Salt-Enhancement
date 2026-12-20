package dev.gaboron.enhancement.smtc

import com.sun.jna.WString
import dev.gaboron.enhancement.ui.WorkshopUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.lang.reflect.ParameterizedType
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

internal fun checkSmtcLyrics() = runBlocking(Dispatchers.Main) {
    WorkshopUi.checkMethods(mediaUpdate)
    val card = MediaCard().apply { install() }
    val executor = managerField("executor") as ExecutorService
    val item = Class.forName("com.xuncorp.pisces.PiscesMediaItem").constructors.single()
    fun song(id: String) = item.newInstance(id, card.title, card.artist, "", "", "")
    val content = Class.forName("com.xuncorp.voxzen.service.PlaybackLyricsContent").constructors.single()
    val document = content.parameterTypes[1].getConstructor(String::class.java, List::class.java)
    fun element(type: java.lang.reflect.Type) = (type as ParameterizedType).actualTypeArguments.single() as Class<*>
    val line = element(document.genericParameterTypes[1]).constructors.single()
    val cell = element(line.genericParameterTypes[2]).constructors.single()
    fun row(time: Long, text: String) = line.newInstance(
        time, time + 1000, listOf(cell.newInstance(time, time + 1000, text)), "译文"
    )
    fun lyrics(id: String, vararg rows: Any) = content.newInstance(id, document.newInstance("", rows.toList()))
    val first = row(1000, " 第一句 🎶 ")
    val second = row(2000, "下一句")
    val blank = row(3000, " ")
    val media = MutableStateFlow<Any?>(null)
    val documents = MutableStateFlow(lyrics("a", first, second, blank))
    val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    val emit = monitor.methods.single { it.name.substringBefore('$') == "updateLyricsLine" }
    fun active(value: Any?) { emit.invoke(monitor.getField("INSTANCE").get(null), value) }
    val warnings = mutableListOf<String>()
    var refresh: (() -> Unit)? = null
    fun enable() = SmtcLyrics({ warnings.add(it) }, { media }, { documents }, onMetadata = {
        check(refresh == null)
        refresh = it
        AutoCloseable { refresh = null }
    })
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
    active(first)
    expect("第一句 🎶", "歌名 - 甲/乙")
    refresh!!()
    expect("第一句 🎶", "歌名 - 甲/乙")
    check(card.updates == 1)
    active(second)
    expect("下一句", "歌名 - 甲/乙")
    active(blank)
    expect("歌名", "甲/乙", "群星")
    active(first)
    expect("第一句 🎶", "歌名 - 甲/乙")
    // The cover was loaded after the first line and SPW republished its own metadata.
    card.title = "歌名"
    card.artist = "丙"
    card.albumArtist = "丙"
    refresh!!()
    expect("第一句 🎶", "歌名 - 丙")
    active(null)
    expect("歌名", "丙")
    active(second)
    expect("下一句", "歌名 - 丙")
    card.title = "歌名"
    card.artist = ""
    card.albumArtist = ""
    media.value = song("b")
    expect("歌名", "")
    documents.value = lyrics("b", first)
    expect("歌名", "")
    active(first)
    expect("第一句 🎶", "歌名")
    card.title = "歌名"
    card.artist = ""
    card.albumArtist = "独唱"
    refresh!!()
    expect("第一句 🎶", "歌名 - 独唱")
    media.value = item.newInstance("c", "新歌", "丁", "", "", "")
    documents.value = lyrics("c", second)
    active(second)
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
    println("SMTC lyric mapping, native line changes, metadata refresh, stale lyrics and restoration passed")
}
