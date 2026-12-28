package dev.gaboron.enhancement.audio

import io.github.gaboron.spwhooks.SpwHooks
import io.github.gaboron.spwhooks.queue.PlaybackModes

internal class BalanceQueue(loader: ClassLoader) : PlaybackModes(loader) {
    private val order = BalanceOrder(hooks)

    fun next(filename: String): String? {
        val state = value.invoke(queue.invoke(controller)) ?: return null
        return order.next(state, filename)
    }
}

internal class BalanceOrder(hooks: SpwHooks) {
    private val layout = hooks.resolve(SpwHooks.QUEUE)
    private val path = hooks.resolve(SpwHooks.MEDIA_PATH)

    fun next(state: Any, filename: String): String? {
        val mode = (layout.mode().invoke(state) as Enum<*>).name
        if (mode !in listOf("Circle", "CircleEnd", "Random")) return null
        val random = mode == "Random"
        val entries = (if (random) layout.shuffled() else layout.original()).invoke(state) as List<*>
        val index = (if (random) layout.shuffledIndex() else layout.index()).invoke(state) as Int
        fun filenameAt(position: Int): String? {
            val entry = entries.getOrNull(position) ?: return null
            val media = layout.media().invoke(entry) ?: return null
            return path.invoke(media) as? String
        }
        if (filenameAt(index) != filename) return null
        val next = if (index == entries.lastIndex && mode == "Circle") 0 else index + 1
        return filenameAt(next)?.takeUnless { it == filename }
    }
}
