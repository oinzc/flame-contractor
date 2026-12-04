package io.github.oinzc.flamecontractor.app

import android.app.Application
import io.github.oinzc.flamecontractor.data.db.FlameDatabase_Impl
import io.github.oinzc.flamecontractor.execution.ServiceDatabaseHolder
import io.github.oinzc.flamecontractor.scheduler.SchedulerDatabaseHolder
import org.junit.Assert.assertSame
import org.junit.Test

class SharedDatabaseHolderTest {
    @Test fun conflictingAttachKeepsFirstRoomInstanceInBothHolders() {
        // Unopened generated Room instances exercise ownership without an Android database runtime.
        val schedulerField = SchedulerDatabaseHolder::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val serviceField = ServiceDatabaseHolder::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val schedulerBefore = schedulerField.get(SchedulerDatabaseHolder)
        val serviceBefore = serviceField.get(ServiceDatabaseHolder)
        try {
            schedulerField.set(SchedulerDatabaseHolder, null)
            serviceField.set(ServiceDatabaseHolder, null)
            val first = FlameDatabase_Impl()
            val conflicting = FlameDatabase_Impl()
            SchedulerDatabaseHolder.attach(first)
            ServiceDatabaseHolder.attach(first)
            SchedulerDatabaseHolder.attach(conflicting)
            ServiceDatabaseHolder.attach(conflicting)
            assertSame(first, SchedulerDatabaseHolder.getInstance(Application()))
            assertSame(first, ServiceDatabaseHolder.getInstance(Application()))
        } finally {
            schedulerField.set(SchedulerDatabaseHolder, schedulerBefore)
            serviceField.set(ServiceDatabaseHolder, serviceBefore)
        }
    }
}
