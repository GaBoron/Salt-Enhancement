@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.library

import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import io.github.gaboron.spwhooks.library.LibrarySearchTargets
import io.github.gaboron.spwhooks.library.SearchFilterPoint

internal class PinyinSearch private constructor(
    val targets: LibrarySearchTargets,
) : AutoCloseable {
    internal val matcher = PinyinMatcher()
    private val handles = mutableListOf<AutoCloseable>()
    @Volatile
    private var active = true

    fun install(registrar: HookRegistrar) {
        try {
            for (point in targets.points) {
                installPoint(registrar, point)
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun installPoint(registrar: HookRegistrar, point: SearchFilterPoint) {
        val pending = ThreadLocal<SearchFilterPoint.Restoration?>()
        handles += registrar.hookMethod(
            point.method.declaringClass.name,
            point.method.name,
            point.method.parameterTypes.map { it.name },
        ) {
            before { call ->
                if (!active) return@before
                val instance = call.thisObject ?: return@before
                val restoration = runCatching {
                    point.prefilter(instance, matcher::shouldPrefilter, matcher::matches)
                }.onFailure {
                    System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "拼音搜索预处理失败", it)
                }.getOrNull()
                if (restoration != null) pending.set(restoration)
            }
            after {
                val restoration = pending.get() ?: return@after
                pending.remove()
                runCatching { restoration.restore() }.onFailure {
                    System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "拼音搜索还原字段失败", it)
                }
            }
        }
    }

    override fun close() {
        active = false
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除拼音搜索 Hook", it)
            }
        }
        handles.clear()
    }

    companion object {
        fun resolve(host: Class<*>): PinyinSearch = PinyinSearch(LibrarySearchTargets.resolve(host))
    }
}
