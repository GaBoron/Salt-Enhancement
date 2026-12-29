@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.cli

import com.xuncorp.spw.workshop.api.*
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.player.LocalPlayer
import dev.gaboron.enhancement.ui.TestPluginSettings
import dev.gaboron.enhancement.ui.TestUiRegistrar
import io.github.gaboron.spwhooks.SpwHooks
import io.github.gaboron.spwhooks.playback.QueueInsertion
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.EventQueue
import java.lang.classfile.ClassFile
import java.lang.classfile.MethodModel
import java.lang.invoke.MethodType
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

fun main(args: Array<String>) {
    check(System.getenv("SPW_CLI_INSTANCE")?.startsWith("check-") == true) { "Run via checkCli for an isolated pipe" }
    checkArguments()
    val host = CliHost()
    WorkshopApi.instance = host
    checkCliSetup(args[1], host.notices)
    val plugin = EnhancementPlugin(PluginContext("test.cli", "1", ".", "1.20.0", Channel.Steam))
    fun client(vararg words: String, exit: Int = 0): String {
        val process = ProcessBuilder(args[0], *words).start()
        val output = CompletableFuture.supplyAsync { process.inputStream.readAllBytes() }
        if (!process.waitFor(9, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("CLI stalled: ${words.toList()}")
        }
        val stdout = output.get().decodeToString().trimEnd()
        val stderr = process.errorStream.readAllBytes().decodeToString().trimEnd()
        check(process.exitValue() == exit && (if (exit == 0) stderr.isEmpty() else stdout.isEmpty())) {
            "${words.toList()} returned ${process.exitValue()}: $stdout / $stderr"
        }
        return if (exit == 0) stdout else stderr
    }

    val help = client("--help")
    check("切换播放" in help && "「命令行」" in help && "uninstall" in help)
    client("open", "next", exit = 2)
    client("play", "", exit = 2)
    // Echo the wire commands for actions that would otherwise alter the real desktop or audio engine.
    CommandPipe().use { pipe ->
        val worker = Thread.ofPlatform().daemon().start { pipe.serve { "0 $it" } }
        try {
            check(client("v+5") == "volume +5" && client("音量", "+5") == "volume +5")
            check(client("x1.25") == "speed 1.25" && client("倍速1.25") == "speed 1.25")
            check(client("m", "r1") == "repeat-one" && client("单曲循环") == "repeat-one")
            check(client("o", "cfg") == "open-settings" && client("打开", "设置") == "open-settings")
            check(client("DL", "开") == "desktop-lyrics 开")
        } finally {
            pipe.stop()
            worker.join()
        }
    }
    plugin.start()
    try {
        client("status", exit = 3)
        host.settings.change("cli_control" to true)
        host.settings.change("cli_control" to true)
        check(host.notices.isEmpty()) { host.notices }
        check(client("p") == "ok")
        client("PP")
        client("切换")
        client("暂停")
        client("next")
        client("n")
        client("上一首")
        check(host.calls == listOf("play", "pause", "play", "pause", "next", "next", "previous"))
        val hidden = Json.parseToJsonElement(client("s")).jsonObject
        check(hidden.getValue("libraryRead").toString() == "false" && hidden.getValue("title").toString() == "null")
        client("q", "test", exit = 1)
        client("play", "one", exit = 1)
        check(host.reads == 0)
        host.granted = true
        val status = Json.parseToJsonElement(client("状态")).jsonObject
        check(status.getValue("title").jsonPrimitive.content == host.song.title)
        check(!status.containsKey("path"))
        val results = Json.parseToJsonElement(client("搜索", "示例", "singer")).jsonArray
        check(results.size == 1 && results[0].jsonObject.getValue("id").jsonPrimitive.content == "one")
        check(client("q", "nothing") == "[]")
        client("pn", "missing", exit = 1)
        checkQueue(host)
        host.granted = false
        client("入队", "one", exit = 1)
        val player = LocalPlayer()
        player.progress(2500, 120000)
        host.calls.clear()
        client("j1:30")
        client("进度", "+10")
        client("seek", "50%")
        client("rw")
        client("nl")
        check(host.calls == listOf("seekTo(90000)", "seekTo(12500)", "seekTo(60000)", "seekTo(0)", "seekTo(3000)"))
        check(client("l") == "第一句")
        check("[00:03.000]第二句" in client("歌词", "lrc"))
        player.progress(6000, 120000)
        check("当前没有歌词" in client("l", exit = 1))
        host.longLyrics = "歌".repeat(20000)
        check(client("ly") == host.longLyrics)
        client("seek", "1:60", exit = 2)
        client("v101", exit = 2)
        client("x4.01", exit = 2)
        client("lyrics", "unknown", exit = 2)
        host.granted = true
        val pending = CompletableFuture<MediaItem>()
        host.pending = pending
        val request = CompletableFuture.runAsync { client("p", "one", exit = 3) }
        check(host.lookup.await(5, TimeUnit.SECONDS))
        EventQueue.invokeAndWait { host.settings.change("cli_control" to false) }
        request.get(5, TimeUnit.SECONDS)
        check(pending.isCancelled)
        client("status", exit = 3)
        host.settings.change("cli_control" to true)
        plugin.update()
        plugin.start()
        client("prev")
        check(host.calls.last() == "previous")
    } finally {
        plugin.stop()
    }
    client("status", exit = 3)
    check(host.notices.isEmpty()) { host.notices }
    println("CLI executable, named pipe, aliases, JSON, playback targets, lyrics, library access and lifecycle passed")
}

private fun checkArguments() {
    check(seekTarget("1:23.456", 0, 90000) == 83456L)
    check(seekTarget("-0.25", 1000, 90000) == 750L)
    check(seekTarget("+15", 80000, 90000) == 90000L)
    check(volumeTarget("+5", 0.25f) == .3f && volumeTarget("-50", .25f) == 0f)
    check(volumeTarget("25%", 1f) == .25f && volumeTarget("+10", .95f) == 1f)
    check(speedTarget("0.5") == .5f && speedTarget("4.00") == 4f)
    for (bad in listOf("1:60", "NaN", "1.2345", "101%", "2e5", "++1", "99999999999999999")) {
        check(runCatching { seekTarget(bad, 0, 90000) }.exceptionOrNull() is CliFailure)
    }
}

// Keep SPW's media and position types, but never invoke the live playback controller.
private fun checkQueue(host: CliHost) = runBlocking {
    val parent = WorkshopApi::class.java.classLoader
    val bindings = object : QueueInsertion(parent) {
        val signatures = listOf(play, add).associate { method ->
            val type = MethodType.methodType(method.returnType, method.parameterTypes.toList())
            method.name to type.describeConstable().orElseThrow()
        }
    }
    val loader = object : ClassLoader(parent) {
        private val stub by lazy {
            val parser = ClassFile.of()
            val bytes = QueueStub::class.java.getResourceAsStream("QueueStub.class")!!.use { it.readBytes() }
            // Narrow the stub's erased parameters to the exact signatures validated by Helper.
            val code = parser.transformClass(parser.parse(bytes)) { builder, element ->
                val name = (element as? MethodModel)?.methodName()?.stringValue()
                val signature = bindings.signatures[name]
                if (element is MethodModel && signature != null) {
                    builder.withMethod(name, signature, element.flags().flagsMask()) {
                        it.with(element.code().orElseThrow())
                    }
                } else {
                    builder.with(element)
                }
            }
            defineClass(null, code, 0, code.size)
        }

        override fun loadClass(name: String) =
            if (name == SpwHooks.CONTROLLER) stub else super.loadClass(name)
    }
    val commands = LibraryCommands(lazy { QueueCommands(loader) })
    queueActions.clear()
    for (action in listOf("play", "play-next", "enqueue")) commands.execute(action, host.song.id)
    check(queueActions == listOf("play", "AfterCurrent", "AtQueueEnd"))
}

internal val queueActions = mutableListOf<String>()

internal object QueueStub {
    private val hooks = SpwHooks(WorkshopApi::class.java.classLoader)

    fun addToPlay(item: Any) {
        check(hooks.resolve(SpwHooks.MEDIA_ID).invoke(item) == "one")
        check(hooks.resolve(SpwHooks.MEDIA_PATH).invoke(item) == "test.flac")
        queueActions += "play"
    }

    fun addToPlayNext(position: Enum<*>, vararg items: Any) {
        check(hooks.resolve(SpwHooks.MEDIA_ID).invoke(items.single()) == "one")
        queueActions += position.name
    }
}

private class CliHost(val settings: TestPluginSettings = TestPluginSettings(TestUiRegistrar(emptySet()))) :
    WorkshopApi by settings {
    val calls = CopyOnWriteArrayList<String>()
    val notices = LinkedBlockingQueue<String>()
    val song = MediaItem("示例 \"歌名\" 🎶", "Singer", "Album", "", "test.flac", id = "one", readable = true)
    @Volatile var granted = false
    @Volatile var reads = 0
    @Volatile var longLyrics: String? = null
    @Volatile var pending: CompletableFuture<MediaItem>? = null
    val lookup = CountDownLatch(1)
    private var playing = false

    override val manager = object : WorkshopApi.Manager by settings.manager {
        override fun isPermissionGranted(permission: PluginPermission) = granted && permission == PluginPermission.LIBRARY_READ
    }

    override val ui = stub<WorkshopApi.Ui> { _, args -> notices.add(args.first() as String) }
    override val playback = stub<WorkshopApi.Playback> { name, args ->
        when (name) {
            "isPlaying" -> playing
            "getCurrentMediaItem" -> {
                reads++
                check(granted)
                song
            }
            "getLyricsLines" -> longLyrics?.let { listOf(LyricsLine(0, 1, emptyList(), it, "")) } ?: listOf(
                LyricsLine(1000, 3000, emptyList(), "第一句", ""),
                LyricsLine(3000, 5000, emptyList(), "第二句", "")
            )
            else -> {
                check(EventQueue.isDispatchThread())
                if (name == "play" || name == "pause") playing = name == "play"
                calls.add(if (args.isEmpty()) name else "$name(${args.single()})")
            }
        }
    }
    override val library = stub<WorkshopApi.Library> { name, args ->
        reads++
        check(granted)
        when (name) {
            "getAllTracks" -> CompletableFuture.completedFuture(listOf(song))
            "getTrackById" -> pending?.also { lookup.countDown() }
                ?: CompletableFuture.completedFuture(song.takeIf { args.single() == song.id })
            else -> error(name)
        }
    }

    private inline fun <reified T> stub(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T
}
