@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class,
)

package dev.gaboron.enhancement.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondary
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.ui.TestPluginSettings
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.checkWorkshopSites
import io.github.gaboron.spwhooks.library.TrackRowTargets
import io.github.gaboron.spwhooks.queue.TrackQueueActions

fun main() {
    checkHostResolutionAndSetting()
    checkHoverOverlayAndClicks()
    println("Track hover queue targets, plugin setting lifecycle, hover visibility, and variant plus clicks passed")
}

private fun checkHostResolutionAndSetting() {
    val rowTargets = TrackRowTargets.resolve(WorkshopApi::class.java)
    check(rowTargets.trackType.name == "com.xuncorp.voxzen.data.entity.Track")
    TrackQueueActions.resolve(WorkshopApi::class.java)

    val site = rowTargets.trackItemSite
    checkWorkshopSites(after = listOf(site))

    val hooks = TestUiRegistrar(emptySet(), observers = setOf(site))
    val settings = TestPluginSettings(hooks)
    WorkshopApi.instance = settings
    val plugin = EnhancementPlugin(PluginContext("test.track.hover.queue", "1", ".", "1.21.0", Channel.Steam))
    plugin.start()
    try {
        check(hooks.registered.isEmpty())
        settings.change("track_hover_queue_actions" to true)
        check(hooks.registered.keys == setOf(site))
        check(settings.permissionChecks > 0)
        settings.change()
        check(hooks.registered.isEmpty())
        settings.change("track_hover_queue_actions" to true)
        check(hooks.registered.keys == setOf(site))
    } finally {
        plugin.stop()
    }
    check(hooks.registered.isEmpty())
}

private fun checkHoverOverlayAndClicks() {
    var addedNext = 0
    var addedEnd = 0
    var rowClicks = 0
    var rightClicks = 0
    var activeTrack by mutableStateOf("track-1")
    val addedTracks = mutableListOf<Pair<String, String>>()

    // Mirror SPW's real SelectableLazyItem hierarchy:
    // Outer Box -> [Backdrop Box (right-click + combinedClickable), Column -> Inner Box -> [TrackItem, our overlay]]
    val scene = ImageComposeScene(width = 600, height = 80, density = Density(1f)) {
        SaltTheme {
            Box(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitPointerEvent()
                                if (down.type == PointerEventType.Press && down.button.isSecondary) {
                                    val up = awaitPointerEvent()
                                    if (up.type == PointerEventType.Release && up.button.isSecondary &&
                                        up.changes.none { it.isConsumed }
                                    ) {
                                        rightClicks += 1
                                    }
                                }
                            }
                        }
                        .clickable { rowClicks += 1 },
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Box(modifier = Modifier.fillMaxWidth().height(56.dp)) {
                            Text("Sample Song $activeTrack")
                        }
                        TrackHoverQueueSiblingOverlay(
                            trackKey = activeTrack,
                            layoutKey = "default",
                            onAddAfterCurrent = {
                                addedNext += 1
                                addedTracks += activeTrack to "next"
                            },
                            onAddToEnd = {
                                addedEnd += 1
                                addedTracks += activeTrack to "end"
                            },
                        )
                    }
                }
            }
        }
    }
    try {
        var time = 0L
        fun pump(stepMs: Long = 16L) {
            time += stepMs * 1_000_000L
            scene.render(time).close()
        }
        fun findNode(label: String) = scene.semanticsOwners
            .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            .firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
            }

        pump()
        check(findNode(QueueAddVariant.AfterCurrent.label) == null) { "Buttons should be hidden before hover" }
        check(findNode(QueueAddVariant.AtQueueEnd.label) == null) { "Buttons should be hidden before hover" }

        // Hover over the song row.
        scene.sendPointerEvent(PointerEventType.Enter, Offset(120f, 28f))
        scene.sendPointerEvent(PointerEventType.Move, Offset(120f, 28f))
        repeat(10) { pump() }

        val nextNode = checkNotNull(findNode(QueueAddVariant.AfterCurrent.label)) {
            "Play-next plus button should appear on row hover"
        }
        val endNode = checkNotNull(findNode(QueueAddVariant.AtQueueEnd.label)) {
            "Append-end plus button should appear on row hover"
        }
        check(nextNode.boundsInRoot.right <= endNode.boundsInRoot.left) {
            "Play-next button should sit to the left of append-end button"
        }
        check(endNode.boundsInRoot.right <= 600f - 104f) {
            "Buttons should sit left of duration and right-side controls, got ${endNode.boundsInRoot}"
        }

        // Click play-next plus button.
        val nextCenter = nextNode.boundsInRoot.center
        scene.sendPointerEvent(PointerEventType.Move, nextCenter)
        pump()
        scene.sendPointerEvent(PointerEventType.Press, nextCenter, button = PointerButton.Primary)
        pump()
        scene.sendPointerEvent(PointerEventType.Release, nextCenter, button = PointerButton.Primary)
        pump()
        check(addedNext == 1 && addedEnd == 0 && rowClicks == 0) {
            "Expected addedNext=1, addedEnd=0, rowClicks=0, got $addedNext/$addedEnd/$rowClicks"
        }

        // Click append-end plus button.
        val endCenter = endNode.boundsInRoot.center
        scene.sendPointerEvent(PointerEventType.Move, endCenter)
        pump()
        scene.sendPointerEvent(PointerEventType.Press, endCenter, button = PointerButton.Primary)
        pump()
        scene.sendPointerEvent(PointerEventType.Release, endCenter, button = PointerButton.Primary)
        pump()
        check(addedNext == 1 && addedEnd == 1 && rowClicks == 0) {
            "Expected addedNext=1, addedEnd=1, rowClicks=0, got $addedNext/$addedEnd/$rowClicks"
        }

        // Click on the row away from the buttons should still pass through to the row.
        scene.sendPointerEvent(PointerEventType.Move, Offset(120f, 28f))
        pump()
        scene.sendPointerEvent(PointerEventType.Press, Offset(120f, 28f), button = PointerButton.Primary)
        pump()
        scene.sendPointerEvent(PointerEventType.Release, Offset(120f, 28f), button = PointerButton.Primary)
        pump()
        check(rowClicks == 1) { "Row click away from overlay buttons should pass through, got $rowClicks" }

        // Right-click on the row must still reach SPW's backdrop context menu handler unobstructed.
        scene.sendPointerEvent(PointerEventType.Press, Offset(120f, 28f), button = PointerButton.Secondary)
        pump()
        scene.sendPointerEvent(PointerEventType.Release, Offset(120f, 28f), button = PointerButton.Secondary)
        pump()
        check(rightClicks == 1) { "Right-click context menu on row must remain unobstructed, got $rightClicks" }

        // Leave row and wait for fade-out.
        scene.sendPointerEvent(PointerEventType.Exit, Offset(120f, 75f))
        repeat(10) { pump() }
        check(findNode(QueueAddVariant.AfterCurrent.label) == null) { "Buttons should hide after hover exit" }
        check(findNode(QueueAddVariant.AtQueueEnd.label) == null) { "Buttons should hide after hover exit" }

        // Simulate LazyColumn reusing the same composition slot for another track after scrolling.
        activeTrack = "track-2"
        pump()
        scene.sendPointerEvent(PointerEventType.Move, Offset(120f, 28f))
        repeat(10) { pump() }
        val reusedNext = checkNotNull(findNode(QueueAddVariant.AfterCurrent.label)) {
            "Buttons must still appear after LazyColumn reuses the slot for a new track"
        }
        val reusedCenter = reusedNext.boundsInRoot.center
        scene.sendPointerEvent(PointerEventType.Move, reusedCenter)
        pump()
        scene.sendPointerEvent(PointerEventType.Press, reusedCenter, button = PointerButton.Primary)
        pump()
        scene.sendPointerEvent(PointerEventType.Release, reusedCenter, button = PointerButton.Primary)
        pump()
        check(addedTracks.lastOrNull() == ("track-2" to "next")) {
            "Expected reused slot click to target track-2, got $addedTracks"
        }
    } finally {
        scene.close()
    }
}
