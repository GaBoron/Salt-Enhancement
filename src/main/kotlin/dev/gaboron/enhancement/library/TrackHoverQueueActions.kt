@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.library

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import io.github.gaboron.spwhooks.library.TrackRowTargets
import io.github.gaboron.spwhooks.queue.QueueInsertPosition
import io.github.gaboron.spwhooks.queue.TrackQueueActions
import java.util.Collections
import java.util.WeakHashMap

internal class TrackHoverQueueActions private constructor(
    val targets: TrackRowTargets,
    private val addTrack: (Any, QueueInsertPosition) -> Unit,
    private val warn: (String) -> Unit,
) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()
    private var active by mutableStateOf(true)
    private val lastLazyItemScope = ThreadLocal<Any?>()
    private val hoverByRow: MutableMap<Any, MutableState<Boolean>> =
        Collections.synchronizedMap(WeakHashMap())

    fun install(registrar: HookRegistrar) {
        try {
            val factoryMethod = targets.scopeFactoryMethod
            handles += registrar.hookMethod(
                factoryMethod.declaringClass.name,
                factoryMethod.name,
                factoryMethod.parameterTypes.map { it.name },
            ) {
                after { call ->
                    if (!active) return@after
                    val rowKey = call.args.firstOrNull() ?: return@after
                    val scope = call.result ?: return@after
                    val hovered = runCatching { targets.isRowHovered(scope) }.getOrDefault(false)
                    publishHover(rowKey, hovered)
                    lastLazyItemScope.set(rowKey)
                }
            }

            val site = targets.trackItemSite
            handles += registrar.afterComposable(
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
                val rememberedKey = remember(track) { arrayOfNulls<Any>(1) }
                val rowKey = lastLazyItemScope.get()?.also { rememberedKey[0] = it }
                    ?: rememberedKey[0]
                    ?: return@afterComposable
                val hovered = readHover(rowKey)
                DisposableEffect(rowKey) {
                    onDispose { hoverByRow.remove(rowKey) }
                }
                TrackHoverQueueSiblingOverlay(
                    hovered = hovered,
                    layoutKey = properties,
                    onAddAfterCurrent = { enqueue(track, QueueInsertPosition.AfterCurrent) },
                    onAddToEnd = { enqueue(track, QueueInsertPosition.AtQueueEnd) },
                )
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun publishHover(rowKey: Any, hovered: Boolean) {
        val state = synchronized(hoverByRow) {
            hoverByRow.getOrPut(rowKey) { mutableStateOf(hovered) }
        }
        if (state.value != hovered) state.value = hovered
    }

    private fun readHover(rowKey: Any): Boolean =
        synchronized(hoverByRow) {
            hoverByRow.getOrPut(rowKey) { mutableStateOf(false) }
        }.value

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
        lastLazyItemScope.remove()
        hoverByRow.clear()
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除歌曲悬停快捷加队 Hook", it)
            }
        }
        handles.clear()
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
