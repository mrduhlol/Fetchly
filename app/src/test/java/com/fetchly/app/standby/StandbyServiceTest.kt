package com.fetchly.app.standby

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyServiceTest {
    @Test fun `both request and promotion have to succeed to show an active tile`() {
        assertFalse(tryStandbyStart { throw IllegalStateException("foreground start denied") })
        assertFalse(tryStandbyStart { throw SecurityException("permission denied") })
        assertTrue(tryStandbyStart { })
    }

    @Test fun `late touch stops only its start id and active touch resets the timer`() {
        val stopped = mutableListOf<Int>()
        var resets = 0
        handleStandbyTouch(false, 17, { resets++ }) { stopped.add(it) }
        assertEquals(listOf(17), stopped)
        assertEquals(0, resets)
        handleStandbyTouch(true, 18, { resets++ }) { stopped.add(it) }
        assertEquals(listOf(17), stopped)
        assertEquals(1, resets)
    }
}
