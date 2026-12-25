package org.ippoan.nightring.core

import org.ippoan.nightring.core.PhoneState.*
import org.junit.Assert.*
import org.junit.Test

class CallTrackerTest {
    private var rec = CallRecord()
    private fun send(state: PhoneState, number: String? = null, night: Boolean = true): CallEffect {
        val (next, effect) = onPhoneState(rec, state, number, night)
        rec = next
        return effect
    }

    @Test fun 着信して切れたら警報() {
        // 同じ状態が番号なし・番号ありの 2 回届く
        assertEquals(CallEffect.YIELD_TO_CALL, send(RINGING))
        assertEquals(CallEffect.YIELD_TO_CALL, send(RINGING, "0312345678"))
        assertEquals(CallEffect.START_ALARM, send(IDLE))
        assertEquals("0312345678", rec.number)
        assertEquals("2 回目の IDLE では鳴らし直さない", CallEffect.NONE, send(IDLE, "0312345678"))
    }

    @Test fun 番号ありの後に番号なしが来ても番号を失わない() {
        send(RINGING, "0312345678"); send(RINGING); send(IDLE)
        assertEquals("0312345678", rec.number)
    }

    @Test fun 出たら鳴らさない() {
        send(RINGING, "1")
        assertEquals(CallEffect.CLEAR_ALARM, send(OFFHOOK))
        assertEquals(CallEffect.NONE, send(IDLE))
    }

    @Test fun 自分からかけた電話では鳴らさない() {
        assertEquals(CallEffect.CLEAR_ALARM, send(OFFHOOK))
        assertEquals(CallEffect.NONE, send(IDLE))
    }

    @Test fun 夜間でなければ鳴らさない() {
        send(RINGING, "1", night = false)
        assertEquals(CallEffect.NONE, send(IDLE, night = false))
    }

    @Test fun 着信中に夜間が終わっても鳴らす() {
        send(RINGING, "1", night = true)
        assertEquals(CallEffect.START_ALARM, send(IDLE, night = false))
    }

    @Test fun 非通知でも鳴らす() {
        send(RINGING); send(RINGING, "")
        assertEquals(CallEffect.START_ALARM, send(IDLE))
        assertNull(rec.number)
    }

    @Test fun 続けて別の相手から不在なら新しい番号() {
        send(RINGING, "1"); send(IDLE)
        send(RINGING)
        assertNull("前の番号を引き継がない", rec.number)
        send(RINGING, "2")
        assertEquals(CallEffect.START_ALARM, send(IDLE))
        assertEquals("2", rec.number)
    }

    @Test fun 通話中の割り込み着信では鳴らさない() {
        send(OFFHOOK); send(RINGING, "2")
        assertEquals(CallEffect.CLEAR_ALARM, send(OFFHOOK))
        assertEquals(CallEffect.NONE, send(IDLE))
    }

    @Test fun 通話終了を取りこぼしても次の不在は鳴る() {
        send(OFFHOOK) // この後の IDLE が届かなかった
        send(RINGING, "3")
        assertEquals(CallEffect.START_ALARM, send(IDLE))
    }
}
