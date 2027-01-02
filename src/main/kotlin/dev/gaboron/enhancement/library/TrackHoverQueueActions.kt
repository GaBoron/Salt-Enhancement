@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import io.github.gaboron.spwhooks.library.TrackRowTargets
import io.github.gaboron.spwhooks.queue.QueueInsertPosition
import io.github.gaboron.spwhooks.queue.TrackQueueActions

internal class TrackHoverQueueActions private constructor(
    val targets: TrackRowTargets,
    private val addTrack: (Any, QueueInsertPosition) -> Unit,
    private val warn: (String) -> Unit,
) : AutoCloseable {
    private var handle: AutoCloseable? = null
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar) {
        val site = targets.trackItemSite
        handle = registrar.afterComposable(
            site.method.declaringClass.name,
            site.method.name,
            site.caller,
            site.parameters,
            50,
        ) { call ->
            if (!active) return@afterComposable
            val track = call.arguments.firstOrNull() ?: return@afterComposable
            if (!targets.trackType.isInstance(track)) return@afterComposable
            val properties = call.arguments.getOrNull(2)
            TrackHoverQueueSiblingOverlay(
                trackKey = track,
                layoutKey = properties,
                onAddAfterCurrent = { enqueue(track, QueueInsertPosition.AfterCurrent) },
                onAddToEnd = { enqueue(track, QueueInsertPosition.AtQueueEnd) },
            )
        }
    }

    private fun enqueue(track: Any, position: QueueInsertPosition) {
        runCatching {
            addTrack(track, position)
        }.onFailure { failure ->
            System.getLogger(javaClass.name).log(
                System.Logger.Level.WARNING,
                "无法将歌曲添加到播放队列 ($position)",
                failure,
            )
            warn("无法将歌曲添加到播放队列，请检查插件与当前 SPW 版本是否兼容。")
        }
    }

    override fun close() {
        active = false
        val current = handle
        handle = null
        if (current != null) {
            runCatching { current.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除歌曲悬停快捷加队 Hook", it)
            }
        }
    }

    companion object {
        fun resolve(host: Class<*>, warn: (String) -> Unit): TrackHoverQueueActions {
            val targets = TrackRowTargets.resolve(host)
            val queueActions = TrackQueueActions.resolve(host)
            return TrackHoverQueueActions(
                targets = targets,
                addTrack = queueActions::addTrack,
                warn = warn,
            )
        }
    }
}
