package org.ippoan.nightring.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class CallRowsTest {
    private fun call(number: String?, type: Int, name: String? = null, at: Long = 0) = LoggedCall(number, name, type, at)

    @Test fun 続けて同じ相手はまとめる() {
        val rows = callRows(listOf(call("0312345678", 3, at = 9), call("0312345678", 3), call("0312345678", 1), call("0312345678", 3)))
        assertEquals(listOf(2, 1, 1), rows.map { it.count })
        assertEquals("新しいほうの時刻を出す", 9L, rows[0].atMs)
    }

    @Test fun 発信できない番号は押せない() {
        val rows = callRows(listOf(call(null, 3), call("", 3), call("-1", 3), call("*21*0312345678#", 3), call("03-1234-5678", 3, "山田")))
        assertEquals(listOf(null, null, null, null, "0312345678"), rows.map { it.number })
        assertEquals("非通知どうしはまとめない", 5, rows.size)
        assertEquals("山田", rows.last().name)
    }

    @Test fun 時刻の書き方() {
        val zone = ZoneId.of("Asia/Tokyo")
        fun ms(d: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 12, d, h, m, 0, 0, zone).toInstant().toEpochMilli()
        val now = ms(25, 0, 30)
        assertEquals("今日 0:05", callTime(ms(25, 0, 5), now, zone))
        assertEquals("昨日 23:59", callTime(ms(24, 23, 59), now, zone))
        assertEquals("12/23 9:00", callTime(ms(23, 9, 0), now, zone))
    }
}
