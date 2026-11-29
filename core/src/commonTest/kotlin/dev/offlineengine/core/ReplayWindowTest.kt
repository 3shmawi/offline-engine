package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReplayWindowTest {
    @Test
    fun acceptsNewRejectsDuplicates() {
        val w = ReplayWindow()
        assertTrue(w.checkAndUpdate(1))
        assertFalse(w.checkAndUpdate(1))
        assertTrue(w.checkAndUpdate(3))
        assertTrue(w.checkAndUpdate(2), "late but inside the window")
        assertFalse(w.checkAndUpdate(2))
    }

    @Test
    fun windowEdgeIs64() {
        val w = ReplayWindow()
        assertTrue(w.checkAndUpdate(100))
        assertTrue(w.checkAndUpdate(36), "diff 64 is inside")
        assertFalse(w.checkAndUpdate(35), "diff 65 is outside")
    }

    @Test
    fun bigJumpClearsHistory() {
        val w = ReplayWindow()
        assertTrue(w.checkAndUpdate(10))
        assertTrue(w.checkAndUpdate(1_000))
        assertFalse(w.checkAndUpdate(10), "now far outside the window")
        assertTrue(w.checkAndUpdate(999))
    }

    @Test
    fun rejectsZeroAndOutOfRange() {
        val w = ReplayWindow()
        assertFalse(w.checkAndUpdate(0))
        assertFalse(w.checkAndUpdate(-1))
        assertFalse(w.checkAndUpdate(0x1_0000_0000L))
        assertTrue(w.checkAndUpdate(0xFFFF_FFFFL))
    }
}
