@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.library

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
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.lang.classfile.ClassFile
import java.lang.classfile.MethodModel
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier as ReflectModifier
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
    fun extractStateFromLambda(contentLambda: Any?): Any? {
        if (contentLambda == null) return null
        val fields = contentLambda.javaClass.declaredFields.filterNot { ReflectModifier.isStatic(it.modifiers) }
        val exact = fields.firstOrNull { stateType.isAssignableFrom(it.type) }
        if (exact != null && exact.trySetAccessible()) return exact.get(contentLambda)
        for (field in fields) {
            if (field.type == Any::class.java && field.trySetAccessible()) {
                val value = field.get(contentLambda)
                if (stateType.isInstance(value)) return value
            }
        }
        return null
    }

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
        private const val SCROLLBAR_OWNER = "com/xuncorp/voxzen/ui/component/"
        private const val LAZY_GRID_OWNER = "androidx/compose/foundation/lazy/grid/LazyGridDslKt"
        private const val PINYIN_OWNER = "com/xuncorp/voxzen/util/StringUtilKt"

        fun resolve(host: Class<*>): AlphabetIndex {
            val loader = host.classLoader
            val trackUi = DesktopUi(host, "screen.track")
            val artistUi = DesktopUi(host, "screen.artist")
            val albumUi = DesktopUi(host, "screen.album")
            return AlphabetIndex(
                tracks = resolveTracks(trackUi, loader),
                artists = resolveArtists(artistUi, loader),
                albums = resolveAlbums(albumUi, loader),
            )
        }

        private fun resolveTracks(ui: DesktopUi, loader: ClassLoader): TrackIndexBinding = with(ui) {
            val screenOwner = marked("TrackScreen").owner()
            val success = markedIn(screenOwner, "Success")
            val trackLazy = marked("TrackLazyColumn")
            val trackLazyMethod = trackLazy.target()
            val trackLazyOwner = trackLazy.owner()
            val trackLazyCall = success.calls().single {
                it.owner().asInternalName() == trackLazyOwner && it.name().equalsString(trackLazyMethod.name)
            }
            check(trackLazyCall.type().equalsString(trackLazy.methodType().stringValue()))
            val trackStateType = trackLazyMethod.parameterTypes[2]
            val selectableGetter = trackStateType.declaredMethods.single {
                !ReflectModifier.isStatic(it.modifiers) &&
                    it.parameterCount == 0 &&
                    it.returnType.name.startsWith("androidx.compose.ui.")
            }.apply { isAccessible = true }
            val lazyListGetter = selectableGetter.returnType.declaredMethods.single {
                !ReflectModifier.isStatic(it.modifiers) &&
                    it.parameterCount == 0 &&
                    it.returnType == LazyListState::class.java
            }.apply { isAccessible = true }
            val scrollbarCaller = findScrollbarCaller(trackLazyOwner)
            val scrollbar = findScrollbarCall(scrollbarCaller)
            val (keyField, itemsField) = resolveIndexedGroupFields(trackLazyOwner, loader)
            val charKeyType = resolveTrackCharKey(marked("rememberTrackQuickJumpItems"), loader)
            val charKeyField = singleCharField(charKeyType)
            TrackIndexBinding(
                trackLazyCallSite = Site(trackLazyMethod, screenOwner.replace('/', '.')),
                scrollbarSite = Site(scrollbar.target(), scrollbarCaller.owner().replace('/', '.')),
                builder = GroupIndexBuilder(keyField, itemsField, charKeyType, charKeyField, hasHeader = true),
                selectableStateGetter = selectableGetter,
                lazyListStateGetter = lazyListGetter,
            )
        }

        private fun resolveArtists(ui: DesktopUi, loader: ClassLoader): GridIndexBinding = with(ui) {
            val screenOwner = marked("ArtistScreen").owner()
            val content = markedIn(screenOwner, "Content")
            val stateType = content.target().parameterTypes[0]
            val groupsGetter = uniqueGetter(stateType, List::class.java)
            val scrollbarCaller = findScrollbarCaller(screenOwner)
            val gridCall = findLazyGridCall(scrollbarCaller)
            val scrollbar = findScrollbarCall(scrollbarCaller)
            val (keyField, itemsField) = resolveIndexedGroupFields(screenOwner, loader)
            GridIndexBinding(
                gridCallSite = Site(gridCall.target(), scrollbarCaller.owner().replace('/', '.')),
                scrollbarSite = Site(scrollbar.target(), scrollbarCaller.owner().replace('/', '.')),
                stateType = stateType,
                builder = GroupIndexBuilder(keyField, itemsField, Char::class.javaObjectType, null, hasHeader = false),
                groupsGetter = groupsGetter,
                descendingGetter = null,
            )
        }

        private fun resolveAlbums(ui: DesktopUi, loader: ClassLoader): GridIndexBinding = with(ui) {
            val screenOwner = marked("AlbumScreen").owner()
            val content = markedIn(screenOwner, "Content")
            val stateType = content.target().parameterTypes[0]
            val groupsGetter = uniqueGetter(stateType, List::class.java)
            val descendingGetter = findDescendingGetter(markedIn(screenOwner, "ToolButtons"), stateType)
            val scrollbarCaller = findScrollbarCaller(screenOwner)
            val gridCall = findLazyGridCall(scrollbarCaller)
            val scrollbar = findScrollbarCall(scrollbarCaller)
            val (keyField, itemsField) = resolveIndexedGroupFields(screenOwner, loader)
            val charKeyType = resolveAlbumCharKey(markedIn(screenOwner, "albumViewModel"), loader)
            val charKeyField = singleCharField(charKeyType)
            GridIndexBinding(
                gridCallSite = Site(gridCall.target(), scrollbarCaller.owner().replace('/', '.')),
                scrollbarSite = Site(scrollbar.target(), scrollbarCaller.owner().replace('/', '.')),
                stateType = stateType,
                builder = GroupIndexBuilder(keyField, itemsField, charKeyType, charKeyField, hasHeader = false),
                groupsGetter = groupsGetter,
                descendingGetter = descendingGetter,
            )
        }

        private fun DesktopUi.markedIn(owner: String, name: String): MethodModel {
            val marker = "com.xuncorp.voxzen.ui."
            return methods.single { method ->
                method.owner() == owner && method.code().get().any { element ->
                    element is ConstantInstruction &&
                        element.constantValue().toString().let { text ->
                            text.startsWith(marker) && text.contains(".$name (")
                        }
                }
            }
        }

        private fun DesktopUi.findScrollbarCaller(owner: String): MethodModel =
            methods.single { method ->
                method.owner() == owner && method.calls().any(::isScrollbarCall)
            }

        private fun DesktopUi.findLazyGridCall(method: MethodModel): InvokeInstruction =
            method.calls().single {
                it.owner().asInternalName() == LAZY_GRID_OWNER && it.name().equalsString("LazyVerticalGrid")
            }

        private fun DesktopUi.findScrollbarCall(method: MethodModel): InvokeInstruction =
            method.calls().single(::isScrollbarCall)

        private fun isScrollbarCall(call: InvokeInstruction): Boolean =
            call.owner().asInternalName().startsWith(SCROLLBAR_OWNER) &&
                call.type().stringValue().startsWith(
                    "(Landroidx/compose/foundation/layout/BoxScope;" +
                        "Landroidx/compose/foundation/gestures/ScrollableState;" +
                        "Landroidx/compose/ui/Modifier;"
                )

        private fun uniqueGetter(type: Class<*>, returnType: Class<*>): Method =
            type.declaredMethods.single {
                !ReflectModifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == returnType
            }.apply { isAccessible = true }

        private fun DesktopUi.findDescendingGetter(toolButtons: MethodModel, stateType: Class<*>): Method {
            val stateInternal = stateType.name.replace('.', '/')
            val getterName = toolButtons.calls()
                .filter { it.owner().asInternalName() == stateInternal && it.type().equalsString("()Z") }
                .map { it.name().stringValue() }
                .distinct()
                .single()
            return stateType.getDeclaredMethod(getterName).apply { isAccessible = true }
        }

        private fun DesktopUi.resolveIndexedGroupFields(owner: String, loader: ClassLoader): Pair<Field, Field> {
            val groupClass = methods
                .filter { it.owner() == owner }
                .flatMap { it.calls() }
                .filter { it.type().equalsString("()Ljava/util/List;") && it.owner().asInternalName().startsWith("androidx/compose/ui/") }
                .map { it.owner().asInternalName() }
                .distinct()
                .map { loader.loadClass(it.replace('/', '.')) }
                .single { type ->
                    val fields = type.declaredFields.filterNot { ReflectModifier.isStatic(it.modifiers) }
                    fields.size == 2 &&
                        fields[0].type == Any::class.java &&
                        fields[1].type == List::class.java
                }
            val fields = groupClass.declaredFields.filterNot { ReflectModifier.isStatic(it.modifiers) }
            return fields[0].apply { isAccessible = true } to fields[1].apply { isAccessible = true }
        }

        private fun DesktopUi.resolveTrackCharKey(quickJumpHelper: MethodModel, loader: ClassLoader): Class<*> =
            quickJumpHelper.calls()
                .filter { it.type().equalsString("()C") && it.owner().asInternalName().startsWith("androidx/compose/ui/") }
                .map { loader.loadClass(it.owner().asInternalName().replace('/', '.')) }
                .distinct()
                .single()

        private fun DesktopUi.resolveAlbumCharKey(viewModelFactory: MethodModel, loader: ClassLoader): Class<*> {
            val vmClass = viewModelFactory.target().returnType
            val vmBytes = checkNotNull(vmClass.getResourceAsStream("/" + vmClass.name.replace('.', '/') + ".class")) {
                "无法读取 AlbumViewModel 字节码"
            }.use { it.readBytes() }
            val combineInternal = ClassFile.of().parse(vmBytes).methods()
                .flatMap { it.code().orElse(null)?.filterIsInstance<InvokeInstruction>().orEmpty() }
                .filter { it.name().equalsString("<init>") && it.owner().asInternalName().startsWith(vmClass.name.replace('.', '/') + "$") }
                .map { it.owner().asInternalName() }
                .distinct()
                .single()
            val combineBytes = checkNotNull(vmClass.getResourceAsStream("/$combineInternal.class")) {
                "无法读取 AlbumViewModel 排序逻辑字节码"
            }.use { it.readBytes() }
            val instructions = ClassFile.of().parse(combineBytes).methods()
                .single { it.methodName().equalsString("invokeSuspend") }
                .code().get().toList()
            val direct = findPinyinCharKeyClasses(instructions, loader)
            if (direct.isNotEmpty()) return direct.single()
            // SPW 1.21+ extracts album grouping into a helper returning Map.
            val helperKeyClasses = instructions.filterIsInstance<InvokeInstruction>()
                .filter {
                    it.owner().asInternalName().startsWith("androidx/compose/ui/") &&
                        it.type().stringValue().endsWith(")Ljava/util/Map;")
                }
                .flatMap { call ->
                    val helperOwner = call.owner().asInternalName()
                    val helperBytes = vmClass.getResourceAsStream("/$helperOwner.class")?.use { it.readBytes() }
                        ?: return@flatMap emptyList()
                    ClassFile.of().parse(helperBytes).methods()
                        .filter { it.methodName() == call.name() && it.methodType() == call.type() }
                        .flatMap { method ->
                            findPinyinCharKeyClasses(method.code().orElse(null)?.toList().orEmpty(), loader)
                        }
                }
                .distinct()
            return helperKeyClasses.single()
        }

        private fun findPinyinCharKeyClasses(
            instructions: List<java.lang.classfile.CodeElement>,
            loader: ClassLoader,
        ): List<Class<*>> = instructions.indices.mapNotNull { i ->
            val call = instructions[i] as? InvokeInstruction ?: return@mapNotNull null
            if (call.owner().asInternalName() != PINYIN_OWNER || !call.name().equalsString("getPinyinGroupChar")) {
                return@mapNotNull null
            }
            val nextCall = instructions.drop(i + 1).firstOrNull {
                it is InvokeInstruction && it.name().equalsString("<init>") && it.type().equalsString("(C)V")
            } as? InvokeInstruction ?: return@mapNotNull null
            loader.loadClass(nextCall.owner().asInternalName().replace('/', '.'))
        }.distinct()

        private fun singleCharField(type: Class<*>): Field =
            type.declaredFields.single {
                !ReflectModifier.isStatic(it.modifiers) && it.type == Char::class.javaPrimitiveType
            }.apply { isAccessible = true }
    }
}
