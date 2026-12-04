package io.github.oinzc.flamecontractor.scheduler

import android.content.Context
import android.os.PowerManager

/** Each broadcast owns a separate, non-reference-counted lock with a system-enforced upper bound. */
internal object ReceiverWakeLock {
    fun acquire(context: Context, tag: String): () -> Unit {
        var lock: PowerManager.WakeLock? = null
        runCatching {
            lock = context.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
            lock?.setReferenceCounted(false)
            lock?.acquire(12_000L)
        }.onFailure { runCatching { if (lock?.isHeld == true) lock?.release() }; lock = null }
        return { runCatching { if (lock?.isHeld == true) lock?.release() }; Unit }
    }
}
