package io.github.oinzc.flamecontractor.execution

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The service keeps one consumer alive across rescheduling and atomically rechecks before stop. */
internal suspend fun <T : Any> drainCommandQueue(
    dequeue: () -> T?,
    handle: suspend (T) -> Unit,
    reschedule: suspend () -> Unit,
    finishIfEmpty: suspend () -> Boolean,
) {
    while (true) {
        currentCoroutineContext().ensureActive()
        val next = dequeue()
        if (next != null) {
            handle(next)
        } else {
            reschedule()
            if (finishIfEmpty()) return
        }
    }
}
