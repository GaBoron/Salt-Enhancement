@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.cli

import dev.gaboron.enhancement.spwhooks.SpwHooks
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.lang.reflect.Array

internal fun canReadLibrary() = WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)

internal class LibraryCommands(private val queue: Lazy<QueueCommands> = lazy { QueueCommands() }) {
    suspend fun execute(command: String, argument: String): String {
        if (argument.isBlank()) invalid()
        if (!canReadLibrary()) throw CliFailure("请授予 Salt Enhancement「允许读取曲库」权限。")
        val library = WorkshopApi.library
        if (command == "search") {
            val terms = argument.trim().split(Regex("\\s+"))
            val tracks = library.getAllTracks().await()
            val context = currentCoroutineContext()
            val results = tracks.asSequence().filter { track ->
                context.ensureActive()
                track.id.isNotBlank() && terms.all { term ->
                    track.title.contains(term, true) || track.artist.contains(term, true) ||
                        track.album.contains(term, true)
                }
            }.take(20)
            return buildJsonArray {
                for (track in results) {
                    add(buildJsonObject {
                        put("id", track.id)
                        put("title", track.title)
                        put("artist", track.artist)
                        put("album", track.album)
                    })
                }
            }.toString()
        }
        // Resolve IDs in SPW. Never accept a path or arbitrary media fields from the client.
        val track = library.getTrackById(argument).await() ?: throw CliFailure("曲库中没有此 ID，请重新搜索。")
        if (!track.readable || track.path.isBlank()) throw CliFailure("此曲目当前不可用。")
        withContext(Dispatchers.Main) {
            if (!canReadLibrary()) throw CliFailure("读取曲库权限已关闭。")
            queue.value.submit(command, track)
        }
        return "ok"
    }
}

/** Bind the SPW queue on demand so basic commands still work if the desktop API changes. */
internal class QueueCommands(loader: ClassLoader = WorkshopApi::class.java.classLoader) {
    private val type = loader.loadClass(SpwHooks.CONTROLLER)
    private val media = loader.loadClass("com.xuncorp.pisces.PiscesMediaItem")
    private val constructor = media.constructors.single { it.parameterCount == 6 }
    private val play = type.getMethod("addToPlay", media)
    private val add = type.methods.single { it.name == "addToPlayNext" && it.parameterCount == 2 }
    private val positions = add.parameterTypes.first().enumConstants.associateBy { (it as Enum<*>).name }
    private val player by lazy { type.getField("INSTANCE").get(null) }

    fun submit(command: String, track: MediaItem) {
        val item = constructor.newInstance(track.id, track.title, track.artist, track.album, track.albumArtist, track.path)
        if (command == "play") {
            play.invoke(player, item)
            return
        }
        val position = when (command) {
            "play-next" -> "AfterCurrent"
            "enqueue" -> "AtQueueEnd"
            else -> invalid()
        }
        val items = Array.newInstance(media, 1)
        Array.set(items, 0, item)
        add.invoke(player, positions.getValue(position), items)
    }
}
