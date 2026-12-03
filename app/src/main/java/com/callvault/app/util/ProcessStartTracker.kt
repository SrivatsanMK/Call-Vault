package com.callvault.app.util

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Records process initialization time and whether pre-existing WorkManager jobs survived
 * prior to startup rescheduling (distinguishing harmless Recents swipes from real OS Force Stops).
 */
object ProcessStartTracker {
    private val processStartMillis = AtomicLong(0L)
    private val startupWorkPreserved = AtomicReference<Boolean?>(null)

    fun recordProcessStart(nowMillis: Long = System.currentTimeMillis()): Long {
        processStartMillis.compareAndSet(0L, nowMillis)
        return processStartMillis.get()
    }

    fun getProcessStartMillis(): Long =
        processStartMillis.get().takeIf { it > 0L } ?: System.currentTimeMillis()

    fun recordStartupWorkPreserved(preserved: Boolean?) {
        startupWorkPreserved.set(preserved)
    }

    fun wereStartupWorkersPreserved(): Boolean? = startupWorkPreserved.get()

    fun resetForTesting() {
        processStartMillis.set(0L)
        startupWorkPreserved.set(null)
    }
}
