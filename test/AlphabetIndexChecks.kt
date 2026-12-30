@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class,
)

package dev.gaboron.enhancement.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.Text
import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestPluginSettings
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.checkWorkshopSites
import kotlinx.coroutines.runBlocking
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.reflect.Modifier as ReflectModifier

fun main() = runBlocking {
    checkBuildAlphabetIndex()
    checkActiveLetterForIndex()
    checkAlphabetIndexSetting()
    checkLiveBindingBuilders()
    checkFirstFrameScrollbarBeforePublish()
    checkRailRenderingAndSmoothScroll()
    println("Alphabet index builder, hooks, bindings, first-frame sync, sticky headers and continuous scroll passed")
}

private fun checkBuildAlphabetIndex() {
    check(buildAlphabetIndex(emptyList(), hasHeader = true, descending = false, topPadding = 0.dp, bottomPadding = 0.dp) == null)

    val tracks = buildAlphabetIndex(
        groups = listOf('0' to 2, 'a' to 3, 'C' to 1, 'A' to 4, '#' to 2),
        hasHeader = true,
        descending = false,
        topPadding = 40.dp,
        bottomPadding = 60.dp,
    )!!
    check(tracks.topPadding == 40.dp && tracks.bottomPadding == 60.dp)
    check(tracks.entries.map { it.label } == (listOf("0") + ('A'..'Z').map { it.toString() } + "#"))
    // index 0 = QuickPlay header; 0 header = 1 (2 tracks: 2,3); a header = 4 (3 tracks: 5,6,7);
    // C header = 8 (1 track: 9); A dup skipped (4 tracks: 11..14); # header = 15
    check(
        tracks.sections == listOf(
            AlphabetSection('0', 1),
            AlphabetSection('A', 4),
            AlphabetSection('C', 8),
            AlphabetSection('#', 15),
        )
    )
    check(tracks.entries.first { it.key == '0' }.targetIndex == 1)
    check(tracks.entries.first { it.key == 'A' }.targetIndex == 4)
    check(tracks.entries.first { it.key == 'B' }.targetIndex == null)
    check(tracks.entries.first { it.key == 'C' }.targetIndex == 8)
    check(tracks.entries.first { it.key == '#' }.targetIndex == 15)

    val albumsDesc = buildAlphabetIndex(
        groups = listOf('#' to 1, 'Z' to 2, 'M' to 5, '0' to 1, 'α' to 1),
        hasHeader = false,
        descending = true,
        topPadding = 0.dp,
        bottomPadding = 0.dp,
    )!!
    check(
        albumsDesc.sections == listOf(
            AlphabetSection('#', 0),
            AlphabetSection('Z', 1),
            AlphabetSection('M', 3),
            AlphabetSection('0', 8),
            AlphabetSection('Α', 9),
        )
    )
    check(albumsDesc.entries.first().label == "#")
    check(albumsDesc.entries[1].label == "Z")
    check(albumsDesc.entries[26].label == "A")
    check(albumsDesc.entries[27].label == "0")
    check(albumsDesc.entries.last().label == "Α")
    check(albumsDesc.entries.last().targetIndex == 9)
}

private fun checkActiveLetterForIndex() {
    val sections = listOf(AlphabetSection('#', 1), AlphabetSection('A', 4), AlphabetSection('M', 10))
    check(activeLetterForIndex(emptyList(), 0) == null)
    check(activeLetterForIndex(sections, 0) == '#')
    check(activeLetterForIndex(sections, 1) == '#')
    check(activeLetterForIndex(sections, 3) == '#')
    check(activeLetterForIndex(sections, 4) == 'A')
    check(activeLetterForIndex(sections, 9) == 'A')
    check(activeLetterForIndex(sections, 10) == 'M')
    check(activeLetterForIndex(sections, 50) == 'M')
}

private fun checkAlphabetIndexSetting() {
    val feature = AlphabetIndex.resolve(WorkshopApi::class.java)
    val observers = listOf(
        feature.tracks.trackLazyCallSite,
        feature.tracks.scrollbarSite,
        feature.artists.gridCallSite,
        feature.artists.scrollbarSite,
        feature.albums.gridCallSite,
        feature.albums.scrollbarSite,
    )
    checkWorkshopSites(after = observers)

    val hooks = TestUiRegistrar(emptySet(), observers = observers.toSet())
    val settings = TestPluginSettings(hooks)
    WorkshopApi.instance = settings
    val plugin = EnhancementPlugin(PluginContext("test.alphabet.index", "1", ".", "1.20.0", Channel.Steam))
    plugin.start()
    try {
        check(hooks.registered.isEmpty())
        settings.change("alphabet_index" to true)
        check(hooks.registered.keys == observers.toSet())
        check(settings.permissionChecks > 0)
        settings.change()
        check(hooks.registered.isEmpty())
        settings.change("alphabet_index" to true)
        check(hooks.registered.keys == observers.toSet())
    } finally {
        plugin.stop()
    }
    check(hooks.registered.isEmpty())
}

private fun checkLiveBindingBuilders() {
    val feature = AlphabetIndex.resolve(WorkshopApi::class.java)
    val padding = PaddingValues(top = 12.dp, bottom = 24.dp)
    val loader = WorkshopApi::class.java.classLoader

    // Locate real SPW group/state constructors through the resolved DesktopUi metadata.
    val trackUi = DesktopUi(WorkshopApi::class.java, "screen.track")
    val trackLazyOwner = with(trackUi) { marked("TrackLazyColumn").owner() }
    val groupCtor = with(trackUi) {
        methods.filter { it.owner() == trackLazyOwner }.flatMap { it.calls() }
            .filter { it.type().equalsString("()Ljava/util/List;") && it.owner().asInternalName().startsWith("androidx/compose/ui/") }
            .map { it.owner().asInternalName() }.distinct()
            .map { loader.loadClass(it.replace('/', '.')) }
            .single { type ->
                val fields = type.declaredFields.filterNot { ReflectModifier.isStatic(it.modifiers) }
                fields.size == 2 && fields[0].type == Any::class.java && fields[1].type == List::class.java
            }
            .getConstructor(Any::class.java, List::class.java)
    }
    val trackCharClass = with(trackUi) {
        marked("rememberTrackQuickJumpItems").calls()
            .filter { it.type().equalsString("()C") && it.owner().asInternalName().startsWith("androidx/compose/ui/") }
            .map { loader.loadClass(it.owner().asInternalName().replace('/', '.')) }
            .distinct().single()
    }
    val trackKeyInterface = trackCharClass.interfaces.single()
    val trackNoneInstance = with(trackUi) {
        val trackLazyOwner = marked("TrackLazyColumn").owner()
        val yearKeyClass = marked("rememberTrackQuickJumpItems").calls()
            .filter { it.type().equalsString("()I") && it.owner().asInternalName().startsWith("androidx/compose/ui/") }
            .map { loader.loadClass(it.owner().asInternalName().replace('/', '.')) }
            .firstOrNull { trackKeyInterface.isAssignableFrom(it) }
        val nonChar = yearKeyClass?.getConstructor(Int::class.javaPrimitiveType)?.newInstance(2024)
        nonChar ?: methods
            .filter { it.owner() == trackLazyOwner }
            .flatMap { it.code().orElse(null)?.filterIsInstance<java.lang.classfile.instruction.FieldInstruction>().orEmpty() }
            .filter { it.opcode() == java.lang.classfile.Opcode.GETSTATIC }
            .map { it.owner().asInternalName() to it.name().stringValue() }
            .distinct()
            .mapNotNull { (owner, fieldName) ->
                runCatching {
                    val cls = loader.loadClass(owner.replace('/', '.'))
                    if (trackKeyInterface.isAssignableFrom(cls) && cls != trackCharClass) {
                        cls.getDeclaredField(fieldName).apply { isAccessible = true }.get(null)
                    } else null
                }.getOrNull()
            }
            .first()
    }
    val trackCharCtor = trackCharClass.getConstructor(Char::class.javaPrimitiveType)

    val trackIndex = feature.tracks.build(
        listOf(
            groupCtor.newInstance(trackCharCtor.newInstance('A'), listOf("1", "2")),
            groupCtor.newInstance(trackCharCtor.newInstance('Z'), listOf("3")),
        ),
        descending = false,
        padding,
    )!!
    check(trackIndex.sections == listOf(AlphabetSection('A', 1), AlphabetSection('Z', 4)))
    check(trackIndex.topPadding == 12.dp && trackIndex.bottomPadding == 24.dp)

    val trackIndexDesc = feature.tracks.build(
        listOf(
            groupCtor.newInstance(trackCharCtor.newInstance('Z'), listOf("1")),
            groupCtor.newInstance(trackCharCtor.newInstance('A'), listOf("2")),
        ),
        descending = true,
        padding,
    )!!
    check(trackIndexDesc.entries.first().label == "#")
    check(trackIndexDesc.entries[1].label == "Z")
    check(trackIndexDesc.entries[27].label == "0")

    // Non-alphabetical TrackGroupKey.None must return null.
    check(feature.tracks.build(listOf(groupCtor.newInstance(trackNoneInstance, listOf("1"))), false, padding) == null)

    // Artists: Character keys, no header.
    val artistStateCtor = feature.artists.stateType.constructors.single()
    val artistSort = artistStateCtor.parameterTypes[3].enumConstants.first()
    val artistState = artistStateCtor.newInstance(
        listOf(
            groupCtor.newInstance('B', listOf("b1", "b2")),
            groupCtor.newInstance('D', listOf("d1")),
        ),
        false,
        3,
        artistSort,
    )
    // Verify state extraction from a captured Kotlin lambda just like LazyVerticalGrid's content lambda.
    val artistContentLambda: () -> Unit = { artistState.hashCode() }
    check(feature.artists.extractStateFromLambda(artistContentLambda) === artistState)
    val artistIndex = feature.artists.build(artistState, padding)!!
    check(artistIndex.sections == listOf(AlphabetSection('B', 0), AlphabetSection('D', 2)))

    // Albums: Pinyin char key works; Year key returns null.
    val albumUi = DesktopUi(WorkshopApi::class.java, "screen.album")
    val albumStateCtor = feature.albums.stateType.constructors.single()
    val albumSort = albumStateCtor.parameterTypes[3].enumConstants.first()
    val vmClass = with(albumUi) { marked("albumViewModel").target().returnType }
    val combineBytes = vmClass.getResourceAsStream(
        "/" + vmClass.name.replace('.', '/') + "\$" +
            java.lang.classfile.ClassFile.of().parse(
                vmClass.getResourceAsStream("/" + vmClass.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
            ).methods().flatMap { it.code().orElse(null)?.filterIsInstance<InvokeInstruction>().orEmpty() }
                .filter { it.name().equalsString("<init>") && it.owner().asInternalName().startsWith(vmClass.name.replace('.', '/') + "$") }
                .map { it.owner().asInternalName().substringAfter('$') }
                .distinct().single() + ".class"
    )!!.use { it.readBytes() }
    val combineCalls = java.lang.classfile.ClassFile.of().parse(combineBytes).methods()
        .single { it.methodName().equalsString("invokeSuspend") }.code().get().toList()
        .filterIsInstance<InvokeInstruction>()
    val albumGroupingCalls = combineCalls + combineCalls
        .filter {
            it.owner().asInternalName().startsWith("androidx/compose/ui/") &&
                it.type().stringValue().endsWith(")Ljava/util/Map;")
        }
        .flatMap { call ->
            val helperBytes = vmClass.getResourceAsStream("/" + call.owner().asInternalName() + ".class")
                ?.use { it.readBytes() } ?: return@flatMap emptyList()
            java.lang.classfile.ClassFile.of().parse(helperBytes).methods()
                .filter { it.methodName() == call.name() && it.methodType() == call.type() }
                .flatMap { it.code().orElse(null)?.filterIsInstance<InvokeInstruction>().orEmpty() }
        }
    val albumCharClass = albumGroupingCalls
        .filter { it.name().equalsString("<init>") && it.type().equalsString("(C)V") }
        .map { loader.loadClass(it.owner().asInternalName().replace('/', '.')) }
        .distinct().single()
    val albumYearClass = albumGroupingCalls
        .filter {
            it.name().equalsString("<init>") &&
                it.type().equalsString("(I)V") &&
                it.owner().asInternalName().startsWith("androidx/compose/ui/")
        }
        .map { loader.loadClass(it.owner().asInternalName().replace('/', '.')) }
        .distinct().single()
    check(albumCharClass != albumYearClass && !ReflectModifier.isAbstract(albumCharClass.modifiers))

    val albumCharState = albumStateCtor.newInstance(
        listOf(
            groupCtor.newInstance(albumCharClass.getConstructor(Char::class.javaPrimitiveType).newInstance('A'), listOf("a1")),
            groupCtor.newInstance(albumCharClass.getConstructor(Char::class.javaPrimitiveType).newInstance('M'), listOf("m1", "m2")),
        ),
        false,
        3,
        albumSort,
        false,
    )
    check(feature.albums.build(albumCharState, padding)!!.sections == listOf(AlphabetSection('A', 0), AlphabetSection('M', 1)))

    val albumYearState = albumStateCtor.newInstance(
        listOf(groupCtor.newInstance(albumYearClass.getConstructor(Int::class.javaPrimitiveType).newInstance(2024), listOf("y1"))),
        false,
        1,
        albumSort,
        true,
    )
    check(feature.albums.build(albumYearState, padding) == null)
}

private fun checkFirstFrameScrollbarBeforePublish() {
    val feature = AlphabetIndex.resolve(WorkshopApi::class.java)
    val data = buildAlphabetIndex(listOf('A' to 5, 'B' to 5), hasHeader = true, descending = false, topPadding = 0.dp, bottomPadding = 0.dp)!!
    val scene = ImageComposeScene(400, 540, Density(1f)) {
        val state = rememberLazyListState()
        Box(Modifier.fillMaxSize()) {
            // Simulate TrackLazyColumn's real composition order: VerticalScrollbar observer
            // reads before afterComposable(TrackLazyColumn) publishes data via SideEffect.
            feature.readData(state)?.let { published ->
                feature.TrackListOverlay(this, state, published)
            }
            feature.PublishData(state, data)
        }
    }
    try {
        var nanos = 16_000_000L
        repeat(4) { scene.render(nanos).close(); nanos += 16_000_000L }
        val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        check(nodes.any { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("A") }) {
            "Rail did not appear on initial render when scrollbar composed before PublishData"
        }
    } finally {
        feature.close()
        scene.close()
    }
}

private suspend fun checkRailRenderingAndSmoothScroll() {
    val feature = AlphabetIndex.resolve(WorkshopApi::class.java)
    try {
        // Test LazyColumn with QuickPlay header + '0', 'A', 'C', 'M', 'Z', '#' groups + pinned stickyHeaders.
        val listGroups = listOf('0' to 5, 'A' to 20, 'C' to 10, 'M' to 20, 'Z' to 20, '#' to 5)
        val listData = buildAlphabetIndex(listGroups, hasHeader = true, descending = false, topPadding = 0.dp, bottomPadding = 0.dp)!!
        val sectionMap = listData.sections.associate { it.key to it.targetIndex }
        val aIdx = sectionMap.getValue('A')
        val cIdx = sectionMap.getValue('C')
        val mIdx = sectionMap.getValue('M')
        val zIdx = sectionMap.getValue('Z')
        lateinit var listStateRef: LazyListState
        val listScene = ImageComposeScene(400, 540, Density(1f)) {
            val state = rememberLazyListState()
            listStateRef = state
            Box(Modifier.fillMaxSize()) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                    item(key = "header") {
                        Text("QuickPlay", modifier = Modifier.fillMaxWidth().height(80.dp))
                    }
                    for ((letter, count) in listGroups) {
                        stickyHeader(key = "h-$letter") {
                            Text("$letter", modifier = Modifier.fillMaxWidth().height(28.dp))
                        }
                        items(count, key = { "$letter-$it" }) { i ->
                            Text("$letter-$i", modifier = Modifier.fillMaxWidth().height(48.dp))
                        }
                    }
                }
                feature.TrackListOverlay(this, state, listData)
            }
        }
        try {
            fun pump(scene: ImageComposeScene, stepNanos: Long = 16_000_000L, start: Long): Long {
                scene.render(start).close()
                return start + stepNanos
            }
            var nanos = 16_000_000L
            repeat(4) { nanos = pump(listScene, start = nanos) }
            val nodes = listScene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            val zeroNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("0") }
            val hashNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("#") }
            val zNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Z") }
            val mNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("M") }
            val cNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("C") }
            val aNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("A") }
            // Rail order must match SPW: '0' at top, 'A'..'Z' in the middle, '#' at bottom.
            check(zeroNode.boundsInRoot.top < aNode.boundsInRoot.top)
            check(zNode.boundsInRoot.bottom <= hashNode.boundsInRoot.top + 0.5f)
            // Rail must stay strictly left of SPW's 11.dp scrollbar on Windows.
            val maxRight = 400f - 11f
            check(zNode.boundsInRoot.right <= maxRight) {
                "Rail overlaps scrollbar region: right=${zNode.boundsInRoot.right}, maxRight=$maxRight"
            }
            check(aNode.boundsInRoot.right <= maxRight)
            check(zNode.config.getOrNull(SemanticsActions.OnClick) != null)
            val bNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("B") }
            check(bNode.config.getOrNull(SemanticsActions.OnClick) == null) { "Missing letter B must not be clickable" }

            // Click Z -> continuously and non-linearly scrolls from 0 to zIdx without snapping or stalling.
            val zCenter = zNode.boundsInRoot.center
            listScene.sendPointerEvent(PointerEventType.Press, zCenter)
            listScene.sendPointerEvent(PointerEventType.Release, zCenter)
            val downTrace = mutableListOf<Int>()
            repeat(120) {
                nanos = pump(listScene, start = nanos)
                downTrace += listStateRef.firstVisibleItemIndex
            }
            check(downTrace.any { it in 1 until zIdx }) { "Expected intermediate frames scrolling to Z, got ${downTrace.take(15)}" }
            check(downTrace.zipWithNext().all { (a, b) -> b >= a }) { "Scroll to Z was not monotonic: ${downTrace.take(30)}" }
            val firstQuarterDelta = downTrace[15] - downTrace[0]
            val lastQuarterDelta = downTrace.last() - downTrace[downTrace.size - 16]
            check(firstQuarterDelta > lastQuarterDelta) {
                "Expected non-linear deceleration (early=$firstQuarterDelta, late=$lastQuarterDelta)"
            }
            check(listStateRef.firstVisibleItemIndex == zIdx && listStateRef.firstVisibleItemScrollOffset == 0) {
                "Expected exact Z header landing ($zIdx, 0), got (${listStateRef.firstVisibleItemIndex}, ${listStateRef.firstVisibleItemScrollOffset})"
            }

            // Click C -> scrolls smoothly up to C header right after A (no header overshoot).
            val cCenter = cNode.boundsInRoot.center
            listScene.sendPointerEvent(PointerEventType.Press, cCenter)
            listScene.sendPointerEvent(PointerEventType.Release, cCenter)
            repeat(120) { nanos = pump(listScene, start = nanos) }
            val cFirstTrack = listStateRef.layoutInfo.visibleItemsInfo.firstOrNull { it.index == cIdx + 1 }
            check(cFirstTrack != null && cFirstTrack.offset == 28) {
                "Expected C-0 right under 28px header, got offset=${cFirstTrack?.offset}"
            }

            // Scroll deep inside M so M's stickyHeader (mIdx) is pinned at offset 0, then click M.
            // Must smoothly scroll UP to the true start of M (mIdx, M-0 right beneath the header).
            listStateRef.scrollToItem(mIdx + 10, 0)
            nanos = pump(listScene, start = nanos)
            val mCenter = mNode.boundsInRoot.center
            listScene.sendPointerEvent(PointerEventType.Press, mCenter)
            listScene.sendPointerEvent(PointerEventType.Release, mCenter)
            val mUpTrace = mutableListOf<Int>()
            repeat(120) {
                nanos = pump(listScene, start = nanos)
                val visible = listStateRef.layoutInfo.visibleItemsInfo
                val contentFirst = firstContentItem(visible)?.index ?: 0
                mUpTrace += contentFirst
            }
            check(mUpTrace.any { it in (mIdx + 2) until (mIdx + 10) }) { "Expected intermediate frames scrolling back to M start, got ${mUpTrace.take(15)}" }
            val mFirstTrack = listStateRef.layoutInfo.visibleItemsInfo.firstOrNull { it.index == mIdx + 1 }
            check(mFirstTrack != null && mFirstTrack.offset == 28) {
                "Expected M-0 right under 28px header, got offset=${mFirstTrack?.offset}"
            }

            // Click A -> continuously scrolls back up to A (right after '0' group, A-0 beneath 28px header).
            val aCenter = aNode.boundsInRoot.center
            listScene.sendPointerEvent(PointerEventType.Press, aCenter)
            listScene.sendPointerEvent(PointerEventType.Release, aCenter)
            val upTrace = mutableListOf<Int>()
            repeat(120) {
                nanos = pump(listScene, start = nanos)
                val visible = listStateRef.layoutInfo.visibleItemsInfo
                val contentFirst = firstContentItem(visible)?.index ?: 0
                upTrace += contentFirst
            }
            check(upTrace.any { it in (aIdx + 2) until mIdx }) { "Expected intermediate frames scrolling to A, got ${upTrace.take(15)}" }
            check(upTrace.zipWithNext().all { (a, b) -> b <= a }) { "Scroll to A was not monotonic: ${upTrace.take(30)}" }
            val aFirstTrack = listStateRef.layoutInfo.visibleItemsInfo.firstOrNull { it.index == aIdx + 1 }
            check(aFirstTrack != null && aFirstTrack.offset == 28) {
                "Expected A-0 right under 28px header, got offset=${aFirstTrack?.offset}"
            }
        } finally {
            listScene.close()
        }

        // Test LazyVerticalGrid rail rendering and click-to-scroll.
        val gridGroups = listOf('A' to 30, 'M' to 30, 'Z' to 30)
        val gridData = buildAlphabetIndex(gridGroups, hasHeader = false, descending = false, topPadding = 0.dp, bottomPadding = 0.dp)!!
        lateinit var gridState: LazyGridState
        val gridScene = ImageComposeScene(400, 540, Density(1f)) {
            val state = rememberLazyGridState()
            gridState = state
            Box(Modifier.fillMaxSize()) {
                LazyVerticalGrid(columns = GridCells.Fixed(3), state = state, modifier = Modifier.fillMaxSize()) {
                    items(90) { i ->
                        Text("card-$i", modifier = Modifier.height(100.dp))
                    }
                }
                feature.GridOverlay(this, state, gridData)
            }
        }
        try {
            var gridNanos = 16_000_000L
            repeat(4) { gridScene.render(gridNanos).close(); gridNanos += 16_000_000L }
            val items = gridState.layoutInfo.visibleItemsInfo
            check(widestVisibleRow(items) == 3)
            check(widestVisibleRow(listOf(items[0], items[3], items[1], items[4], items[2])) == 3)
            val nodes = gridScene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            val mNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("M") }
            val aNode = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("A") }
            check(mNode.boundsInRoot.right <= 400f - 11f)
            val mCenter = mNode.boundsInRoot.center
            gridScene.sendPointerEvent(PointerEventType.Press, mCenter)
            gridScene.sendPointerEvent(PointerEventType.Release, mCenter)
            val gridDown = mutableListOf<Int>()
            repeat(120) {
                gridScene.render(gridNanos).close()
                gridNanos += 16_000_000L
                gridDown += gridState.firstVisibleItemIndex
            }
            check(gridDown.any { it in 1 until 30 }) { "Expected intermediate grid frames to M, got ${gridDown.take(15)}" }
            check(gridDown.zipWithNext().all { (a, b) -> b >= a }) { "Grid scroll to M was not monotonic: ${gridDown.take(30)}" }
            check(gridState.firstVisibleItemIndex == 30) { "Expected M target index 30, got ${gridState.firstVisibleItemIndex}" }
            val aCenter = aNode.boundsInRoot.center
            gridScene.sendPointerEvent(PointerEventType.Press, aCenter)
            gridScene.sendPointerEvent(PointerEventType.Release, aCenter)
            val gridUp = mutableListOf<Int>()
            repeat(120) {
                gridScene.render(gridNanos).close()
                gridNanos += 16_000_000L
                gridUp += gridState.firstVisibleItemIndex
            }
            check(gridUp.any { it in 1 until 30 }) { "Expected intermediate grid frames to A, got ${gridUp.take(15)}" }
            check(gridUp.zipWithNext().all { (a, b) -> b <= a }) { "Grid scroll to A was not monotonic: ${gridUp.take(30)}" }
            check(gridState.firstVisibleItemIndex == 0) { "Expected A target index 0, got ${gridState.firstVisibleItemIndex}" }
        } finally {
            gridScene.close()
        }
    } finally {
        feature.close()
    }
}
