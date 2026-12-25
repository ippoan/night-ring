package org.ippoan.nightring.core

import org.junit.Assert.*
import org.junit.Test

class AlarmPlanTest {
    private val min = 60_000L
    private val start = 1_000_000L
    private fun at(ms: Long) = AlarmPlan.at(start, start + ms, 15 * min)
    private fun step(on: Boolean, untilMin: Long) = AlarmStep(on, start + untilMin * min)

    @Test fun 最初の15分は連続() {
        assertEquals(step(true, 15), at(0))
        assertEquals(step(true, 15), at(15 * min - 1))
    }

    @Test fun その後は5分おきに1分を止めるまで() {
        assertEquals(step(false, 20), at(15 * min))
        assertEquals(step(false, 20), at(20 * min - 1))
        assertEquals(step(true, 21), at(20 * min))
        assertEquals(step(false, 25), at(21 * min))
        assertEquals(step(true, 26), at(25 * min))
        assertEquals(step(true, 616), at(615 * min))
    }
}
