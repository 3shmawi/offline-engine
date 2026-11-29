package dev.offlineengine.core

import dev.offlineengine.core.ReplayWindow.Result.DUPLICATE
import dev.offlineengine.core.ReplayWindow.Result.NEW
import dev.offlineengine.core.ReplayWindow.Result.TOO_OLD
import kotlin.test.Test
import kotlin.test.assertEquals

class ReplayWindowTest {
    @Test
    fun newDuplicateAndLate() {
        val w = ReplayWindow()
        assertEquals(NEW, w.checkAndUpdate(1))
        assertEquals(DUPLICATE, w.checkAndUpdate(1))
        assertEquals(NEW, w.checkAndUpdate(3))
        assertEquals(NEW, w.checkAndUpdate(2), "late but inside the window")
        assertEquals(DUPLICATE, w.checkAndUpdate(2))
    }

    @Test
    fun windowEdgeIs1024() {
        val w = ReplayWindow()
        assertEquals(NEW, w.checkAndUpdate(2_000))
        assertEquals(NEW, w.checkAndUpdate(976), "diff 1024 is inside")
        assertEquals(TOO_OLD, w.checkAndUpdate(975), "diff 1025 is outside")
    }

    @Test
    fun bigJumpForgetsHistoryAsTooOld() {
        val w = ReplayWindow()
        assertEquals(NEW, w.checkAndUpdate(10))
        assertEquals(NEW, w.checkAndUpdate(100_000))
        assertEquals(TOO_OLD, w.checkAndUpdate(10))
        assertEquals(NEW, w.checkAndUpdate(99_999))
    }

    @Test
    fun ringSlotsAreClearedWhenReused() {
        val w = ReplayWindow()
        for (s in 1L..5_000L step 3) assertEquals(NEW, w.checkAndUpdate(s))
        // 4998 was never sent (only 1, 4, 7, …); its ring slot was used by 2950 earlier and must read as unseen.
        assertEquals(NEW, w.checkAndUpdate(4_998))
    }

    @Test
    fun checkDoesNotRecord() {
        val w = ReplayWindow()
        assertEquals(NEW, w.check(5))
        assertEquals(NEW, w.checkAndUpdate(5))
    }

    @Test
    fun rejectsZeroAndOutOfRange() {
        val w = ReplayWindow()
        assertEquals(TOO_OLD, w.checkAndUpdate(0))
        assertEquals(TOO_OLD, w.checkAndUpdate(-1))
        assertEquals(TOO_OLD, w.checkAndUpdate(0x1_0000_0000L))
        assertEquals(NEW, w.checkAndUpdate(0xFFFF_FFFFL))
    }
}
