package io.github.oinzc.flamecontractor.execution

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

internal class OffscreenRendererGoneException : CancellationException("抖音 WebView 渲染进程已退出")

internal class OffscreenRendererLifetime {
    private val gone = CompletableDeferred<Unit>()

    val isGone: Boolean get() = gone.isCompleted

    fun markGone(): Boolean = gone.complete(Unit)

    fun ensureAlive() {
        if (isGone) throw OffscreenRendererGoneException()
    }

    suspend fun <T> whileAlive(block: suspend () -> T): T = coroutineScope {
        ensureAlive()
        val work = async { block() }
        try {
            select {
                gone.onAwait { throw OffscreenRendererGoneException() }
                work.onAwait { result ->
                    ensureAlive()
                    result
                }
            }
        } finally {
            work.cancel()
        }
    }
}
