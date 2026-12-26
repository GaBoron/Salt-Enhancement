@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.library

import io.github.gaboron.spwhooks.library.*

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.Site
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

internal class GroupIndexBuilder(
    private val keyField: Field,
    private val itemsField: Field,
    private val charKeyType: Class<*>,
    private val charKeyField: Field?,
    private val hasHeader: Boolean,
) {
    fun build(groups: List<*>?, descending: Boolean, paddingValues: PaddingValues): AlphabetIndexData? {
        if (groups.isNullOrEmpty()) return null
        val pairs = ArrayList<Pair<Char, Int>>(groups.size)
        for (group in groups) {
            if (group == null) return null
            val key = keyField.get(group) ?: return null
            val char = extractChar(key) ?: return null
            val items = itemsField.get(group) as? List<*> ?: return null
            pairs += char to items.size
        }
        return buildAlphabetIndex(
            groups = pairs,
            hasHeader = hasHeader,
            descending = descending,
            topPadding = paddingValues.calculateTopPadding(),
            bottomPadding = paddingValues.calculateBottomPadding(),
        )
    }

    private fun extractChar(key: Any): Char? = when {
        key is Char -> key
        charKeyType.isInstance(key) && charKeyField != null -> charKeyField.getChar(key)
        else -> null
    }
}

internal class TrackIndexBinding(
    val trackLazyCallSite: Site,
    val scrollbarSite: Site,
    val builder: GroupIndexBuilder,
    private val selectableStateGetter: Method,
    private val lazyListStateGetter: Method,
) {
    fun extractListState(trackLazyColumnState: Any?): LazyListState? {
        if (trackLazyColumnState == null) return null
        val selectable = selectableStateGetter.invoke(trackLazyColumnState) ?: return null
        return lazyListStateGetter.invoke(selectable) as? LazyListState
    }

    fun build(groups: List<*>?, descending: Boolean, paddingValues: PaddingValues): AlphabetIndexData? =
        builder.build(groups, descending, paddingValues)
}

internal class GridIndexBinding(
    val gridCallSite: Site,
    val scrollbarSite: Site,
    val stateType: Class<*>,
    val builder: GroupIndexBuilder,
    private val groupsGetter: Method,
    private val descendingGetter: Method?,
) {
    fun extractStateFromLambda(contentLambda: Any?) = GridTargets.extractStateFromLambda(stateType, contentLambda)

    fun build(state: Any?, paddingValues: PaddingValues): AlphabetIndexData? {
        if (state == null) return null
        val groups = groupsGetter.invoke(state) as? List<*> ?: return null
        val descending = descendingGetter?.invoke(state) as? Boolean ?: false
        return builder.build(groups, descending, paddingValues)
    }
}

internal class AlphabetIndex private constructor(
    val tracks: TrackIndexBinding,
    val artists: GridIndexBinding,
    val albums: GridIndexBinding,
) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()
    private var active by mutableStateOf(true)
    // Weakly keyed by scroll state so detail screens reusing TrackLazyColumn never show a rail,
    // and each page keeps its own reactive state without relying on replaceComposable or ThreadLocal.
    private val dataByState: MutableMap<Any, MutableState<AlphabetIndexData?>> =
        Collections.synchronizedMap(WeakHashMap())

    fun install(registrar: HookRegistrar) {
        try {
            installTracks(registrar)
            installGrid(registrar, artists)
            installGrid(registrar, albums)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    internal fun readData(scrollState: Any): AlphabetIndexData? =
        synchronized(dataByState) {
            // Always allocate and read the state slot so the scrollbar observer subscribes
            // on the first frame even when it composes before PublishData commits.
            dataByState.getOrPut(scrollState) { mutableStateOf(null) }
        }.value

    @Composable
    internal fun PublishData(scrollState: Any, data: AlphabetIndexData?) {
        val holder = synchronized(dataByState) {
            dataByState.getOrPut(scrollState) { mutableStateOf(null) }
        }
        SideEffect {
            if (holder.value != data) holder.value = data
        }
        DisposableEffect(scrollState) {
            onDispose { dataByState.remove(scrollState) }
        }
    }

    private fun installTracks(registrar: HookRegistrar) {
        handles += registrar.afterComposable(
            tracks.trackLazyCallSite.method.declaringClass.name,
            tracks.trackLazyCallSite.method.name,
            tracks.trackLazyCallSite.caller,
            tracks.trackLazyCallSite.parameters,
            50,
        ) { call ->
            val args = call.arguments
            val listState = tracks.extractListState(args[2]) ?: return@afterComposable
            val data = if (active) {
                val groups = args[0] as? List<*>
                val descending = args[4] as? Boolean ?: false
                val padding = args[10] as? PaddingValues
                padding?.let { tracks.build(groups, descending, it) }
            } else null
            PublishData(listState, data)
        }
        handles += registrar.afterComposable(
            tracks.scrollbarSite.method.declaringClass.name,
            tracks.scrollbarSite.method.name,
            tracks.scrollbarSite.caller,
            tracks.scrollbarSite.parameters,
            50,
        ) { call ->
            if (!active) return@afterComposable
            val boxScope = call.arguments[0] as? BoxScope ?: return@afterComposable
            val listState = call.arguments[1] as? LazyListState ?: return@afterComposable
            val data = readData(listState) ?: return@afterComposable
            TrackListOverlay(boxScope, listState, data)
        }
    }

    private fun installGrid(registrar: HookRegistrar, binding: GridIndexBinding) {
        handles += registrar.afterComposable(
            binding.gridCallSite.method.declaringClass.name,
            binding.gridCallSite.method.name,
            binding.gridCallSite.caller,
            binding.gridCallSite.parameters,
            50,
        ) { call ->
            val args = call.arguments
            val gridState = args[2] as? LazyGridState ?: return@afterComposable
            val data = if (active) {
                val padding = args[3] as? PaddingValues
                val state = binding.extractStateFromLambda(args.lastOrNull())
                if (padding != null && state != null) binding.build(state, padding) else null
            } else null
            PublishData(gridState, data)
        }
        handles += registrar.afterComposable(
            binding.scrollbarSite.method.declaringClass.name,
            binding.scrollbarSite.method.name,
            binding.scrollbarSite.caller,
            binding.scrollbarSite.parameters,
            50,
        ) { call ->
            if (!active) return@afterComposable
            val boxScope = call.arguments[0] as? BoxScope ?: return@afterComposable
            val gridState = call.arguments[1] as? LazyGridState ?: return@afterComposable
            val data = readData(gridState) ?: return@afterComposable
            GridOverlay(boxScope, gridState, data)
        }
    }

    @Composable
    internal fun TrackListOverlay(boxScope: BoxScope, scrollState: Any?, data: AlphabetIndexData) {
        val listState = scrollState as? LazyListState ?: return
        val scope = rememberCoroutineScope()
        var jumpJob by remember(listState) { mutableStateOf<Job?>(null) }
        val activeKey by remember(data, listState) {
            derivedStateOf {
                val visible = listState.layoutInfo.visibleItemsInfo
                val content = skipPinnedHeader(visible)
                val firstVisible = content.firstOrNull { it.offset + it.size > 0 }?.index
                    ?: listState.firstVisibleItemIndex
                activeLetterForIndex(data.sections, firstVisible)
            }
        }
        val sectionIndices = remember(data) { data.sections.mapTo(HashSet(data.sections.size)) { it.targetIndex } }
        with(boxScope) {
            AlphabetIndexRail(
                data = data,
                activeKey = activeKey,
                onSelect = { targetIndex ->
                    jumpJob?.cancel()
                    jumpJob = scope.launch {
                        smoothScrollToIndex(
                            state = listState,
                            targetIndex = targetIndex,
                            hasStickyHeaders = true,
                            sectionIndices = sectionIndices,
                        )
                    }
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(
                        top = data.topPadding,
                        bottom = data.bottomPadding,
                        end = scrollbarClearance(),
                    ),
            )
        }
    }

    @Composable
    internal fun GridOverlay(boxScope: BoxScope, scrollState: Any?, data: AlphabetIndexData) {
        val gridState = scrollState as? LazyGridState ?: return
        val scope = rememberCoroutineScope()
        var jumpJob by remember(gridState) { mutableStateOf<Job?>(null) }
        val activeKey by remember(data, gridState) {
            derivedStateOf {
                val firstVisible = gridState.layoutInfo.visibleItemsInfo
                    .firstOrNull { it.offset.y + it.size.height > 0 }?.index
                    ?: gridState.firstVisibleItemIndex
                activeLetterForIndex(data.sections, firstVisible)
            }
        }
        with(boxScope) {
            AlphabetIndexRail(
                data = data,
                activeKey = activeKey,
                onSelect = { targetIndex ->
                    jumpJob?.cancel()
                    jumpJob = scope.launch { smoothScrollToIndex(gridState, targetIndex) }
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(
                        top = data.topPadding,
                        bottom = data.bottomPadding,
                        end = scrollbarClearance(),
                    ),
            )
        }
    }

    override fun close() {
        active = false
        dataByState.clear()
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除字母索引 Hook", it)
            }
        }
        handles.clear()
    }

    companion object {
        private fun GroupFields.builder() = GroupIndexBuilder(keyField, itemsField, charKeyType, charKeyField, hasHeader)
        private fun GridTargets.binding() = GridIndexBinding(gridCallSite, scrollbarSite, stateType, builder.builder(), groupsGetter, descendingGetter)

        fun resolve(host: Class<*>) = with(LibraryIndexTargets.resolve(host)) {
            AlphabetIndex(
                TrackIndexBinding(tracks.trackLazyCallSite, tracks.scrollbarSite, tracks.builder.builder(),
                    tracks.selectableStateGetter, tracks.lazyListStateGetter),
                artists.binding(), albums.binding()
            )
        }
    }
}
