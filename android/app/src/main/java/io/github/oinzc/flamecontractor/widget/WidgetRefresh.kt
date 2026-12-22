package io.github.oinzc.flamecontractor.widget

import java.util.concurrent.ConcurrentHashMap

internal suspend fun <Kind, Snapshot> withWidgetSnapshot(
    placedByKind: Map<Kind, IntArray>,
    load: suspend () -> Snapshot,
    render: (Kind, IntArray, Snapshot) -> Unit,
) {
    if (placedByKind.isEmpty()) return
    val snapshot = load()
    placedByKind.forEach { (kind, ids) -> render(kind, ids, snapshot) }
}

internal class WidgetRenderDiff<T : Any> {
    private data class Entry<T>(val hash: Int, val content: T)
    private val lastRenderById = ConcurrentHashMap<Int, Entry<T>>()

    // Refresh callers serialize publication. Deletion may occur on the receiver thread.
    fun update(id: Int, content: T, publish: () -> Unit) {
        val next = Entry(content.hashCode(), content)
        if (lastRenderById[id] == next) return
        publish()
        lastRenderById[id] = next
    }

    fun forget(id: Int) {
        lastRenderById.remove(id)
    }
}
