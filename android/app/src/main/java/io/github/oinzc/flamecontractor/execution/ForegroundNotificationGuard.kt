package io.github.oinzc.flamecontractor.execution

/** Serializes promotion, progress and removal so a late progress callback cannot recreate a removed notification. */
internal class ForegroundNotificationGuard {
    @Volatile
    var isInForeground: Boolean = false
        private set

    @Synchronized
    fun ensurePromoted(start: () -> Unit, notify: () -> Unit, onDenied: (Exception) -> Unit): Boolean {
        if (isInForeground) {
            update(notify)
            return true
        }
        return try {
            start()
            isInForeground = true
            true
        } catch (ex: SecurityException) {
            onDenied(ex)
            false
        } catch (ex: IllegalStateException) {
            onDenied(ex)
            false
        }
    }

    @Synchronized
    fun update(notify: () -> Unit) {
        if (isInForeground) runCatching(notify)
    }

    @Synchronized
    fun stop(remove: () -> Unit) {
        isInForeground = false
        runCatching(remove)
    }
}
