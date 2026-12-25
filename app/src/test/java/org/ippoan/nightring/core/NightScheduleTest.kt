package org.ippoan.nightring.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class NightScheduleTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private val s = NightSchedule(true, 22 * 60, 6 * 60)
    private fun t(day: Int, h: Int, m: Int = 0) =
        LocalDateTime.of(2027, 1, day, h, m).atZone(zone).toInstant().toEpochMilli()
    private fun on(now: Long, manual: ManualSwitch? = null, sch: NightSchedule = s) = sch.isOn(now, zone, manual)

    @Test fun 日またぎ() {
        assertFalse(on(t(10, 21, 59)))
        assertTrue(on(t(10, 22)))
        assertTrue(on(t(10, 23, 59)))
        assertTrue(on(t(11, 0)))
        assertTrue(on(t(11, 5, 59)))
        assertFalse(on(t(11, 6)))
        assertFalse(on(t(11, 12)))
    }

    @Test fun 日をまたがない設定() {
        val day = NightSchedule(true, 60, 5 * 60)
        assertFalse(on(t(10, 0, 59), sch = day))
        assertTrue(on(t(10, 1), sch = day))
        assertFalse(on(t(10, 5), sch = day))
        assertFalse(on(t(10, 23), sch = day))
    }

    @Test fun 昼に手動ONすると次の終了時刻まで続く() {
        val m = ManualSwitch(true, t(10, 15))
        assertTrue(on(t(10, 15), m))
        assertTrue(on(t(10, 23), m))
        assertTrue(on(t(11, 5, 59), m))
        assertFalse(on(t(11, 6), m))
        assertTrue(on(t(11, 22), m))
    }

    @Test fun 夜に手動OFFすると次の開始時刻まで切れたまま() {
        val m = ManualSwitch(false, t(10, 23))
        assertFalse(on(t(10, 23), m))
        assertFalse(on(t(11, 3), m))
        assertFalse(on(t(11, 12), m))
        assertTrue(on(t(11, 22), m))
    }

    @Test fun 開始前の手動OFFでは今夜は止まらない() =
        assertTrue(on(t(10, 22), ManualSwitch(false, t(10, 21, 30))))

    @Test fun 自動切替なしなら手動だけ() {
        val off = NightSchedule(false, 22 * 60, 6 * 60)
        assertFalse(on(t(10, 23), sch = off))
        assertTrue(on(t(15, 12), ManualSwitch(true, t(10, 12)), off))
        assertNull(off.nextBoundary(t(10, 23), zone))
    }

    @Test fun 開始と終了が同じなら自動切替なし() {
        val same = NightSchedule(true, 600, 600)
        assertFalse(on(t(10, 10), sch = same))
        assertNull(same.nextBoundary(t(10, 10), zone))
    }

    @Test fun 時計が戻っても手動が効く() =
        assertTrue(on(t(10, 12), ManualSwitch(true, t(10, 13))))

    @Test fun 次の切り替え時刻() {
        assertEquals(t(10, 22), s.nextBoundary(t(10, 12), zone))
        assertEquals(t(11, 6), s.nextBoundary(t(10, 22), zone))
        assertEquals(t(11, 6), s.nextBoundary(t(11, 5, 59), zone))
        assertEquals(t(11, 22), s.nextBoundary(t(11, 6), zone))
        assertEquals(t(11, 22), s.nextStart(t(10, 23), zone))
    }

    @Test fun 夏時間でも境界の時刻で切り替わる() {
        val ny = ZoneId.of("America/New_York")
        fun at(d: Int, h: Int, m: Int = 0) = LocalDateTime.of(2027, 3, d, h, m).atZone(ny).toInstant().toEpochMilli()
        assertTrue(s.isOn(at(14, 5, 59), ny, null))
        assertFalse(s.isOn(at(14, 6), ny, null))
        assertEquals(at(14, 6), s.nextBoundary(at(13, 23), ny))
    }
}
