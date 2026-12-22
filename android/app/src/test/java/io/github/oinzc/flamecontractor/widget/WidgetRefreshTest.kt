package io.github.oinzc.flamecontractor.widget

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetRefreshTest {
    @Test
    fun allPlacedKindsShareOneSnapshotQuery() = runTest {
        var queries = 0
        val rendered = mutableListOf<Pair<Int, Int>>()
        withWidgetSnapshot(
            placedByKind = (1..5).associateWith { intArrayOf(it + 100) },
            load = { ++queries },
        ) { _, ids, snapshot ->
            rendered += ids.single() to snapshot
        }
        assertEquals(1, queries)
        assertEquals((101..105).map { it to 1 }, rendered)
    }

    @Test
    fun noPlacedWidgetsDoNotQuery() = runTest {
        withWidgetSnapshot(
            placedByKind = emptyMap<Int, IntArray>(),
            load = { error("No placed widgets") },
        ) { _, _, _: Unit -> error("No views to render") }
    }

    @Test
    fun unchangedContentSkipsRenderButChangedOrDeletedContentRenders() {
        val diff = WidgetRenderDiff<String>()
        val renders = mutableListOf<String>()
        diff.update(1, "Aa") { renders += "initial" }
        diff.update(1, "Aa") { renders += "duplicate" }
        diff.update(1, "BB") { renders += "hash collision" }
        diff.forget(1)
        diff.update(1, "BB") { renders += "new widget" }
        assertEquals(listOf("initial", "hash collision", "new widget"), renders)
    }

    @Test
    fun failedPublishCanBeRetried() {
        val diff = WidgetRenderDiff<String>()
        runCatching { diff.update(1, "aa") { error("Launcher unavailable") } }
        var renders = 0
        diff.update(1, "aa") { renders++ }
        assertEquals(1, renders)
    }
}
