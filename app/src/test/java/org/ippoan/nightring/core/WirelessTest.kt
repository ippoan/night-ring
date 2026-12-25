package org.ippoan.nightring.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class WirelessTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private val known = setOf("home", "office")
    private val window = NightSchedule(true, 8 * 60, 20 * 60)
    private fun at(h: Int) = LocalDateTime.of(2027, 1, 10, h, 0).atZone(zone).toInstant().toEpochMilli()
    private fun want(ssid: String?, w: NightSchedule? = null, h: Int = 12) = wantWireless(ssid, known, w, at(h), zone)

    @Test fun SSIDの引用符と不明() {
        assertEquals("home", cleanSsid("\"home\""))
        assertEquals("a\"b", cleanSsid("\"a\"b\""))
        assertNull(cleanSsid("<unknown ssid>"))
        assertNull(cleanSsid("\"\""))
        assertNull(cleanSsid(null))
    }

    @Test fun 覚えたWiFiだけ() {
        assertTrue(want("home"))
        assertTrue(want("office"))
        assertFalse(want("cafe"))
        assertFalse(want(null))
    }

    @Test fun 時間帯の中だけ() {
        assertTrue(want("home", window))
        assertFalse(want("home", window, 20))
        assertFalse(want("home", window, 7))
        assertFalse("時間帯の中でも知らない Wi-Fi では入れない", want("cafe", window))
    }

    @Test fun 最後の判断を読む() {
        assertTrue(wantedByKey(decideWireless(1, true, null, false).first))
        assertFalse(wantedByKey(decideWireless(1, false, null, false).first))
        assertFalse(wantedByKey(null))
    }

    @Test fun 変わったときだけ動く() {
        val (k1, a1) = decideWireless(1, true, null, false)
        assertEquals(WirelessAction.TURN_ON, a1)
        assertEquals("同じ接続の間は手動 OFF を上書きしない", WirelessAction.NONE, decideWireless(1, true, k1, true).second)
        assertEquals("つなぎ直したら入れる", WirelessAction.TURN_ON, decideWireless(2, true, k1, true).second)
        assertEquals("時間帯が終わったら切る", WirelessAction.TURN_OFF, decideWireless(1, false, k1, true).second)
        assertEquals("手動で入れたものは切らない", WirelessAction.NONE, decideWireless(1, false, k1, false).second)
    }
}
