package org.ippoan.nightring.core

enum class PhoneState { IDLE, RINGING, OFFHOOK }

/** 保存しておく着信の状態。プロセスが落ちても次の PHONE_STATE で続きを判定できる。 */
data class CallRecord(
    val state: PhoneState = PhoneState.IDLE,
    val number: String? = null,
    /** 出られなかったら警報を鳴らす着信か (夜間モード中、または警報中にかかってきた) */
    val watch: Boolean = false,
)

enum class CallEffect {
    NONE,
    /** 着信中。警報と全画面を引っ込めて、電話アプリの応答画面を見せる */
    YIELD_TO_CALL,
    /** 電話に出た、または自分からかけた。警報は終わり */
    CLEAR_ALARM,
    /** 出られなかった。警報を始める */
    START_ALARM,
}

/**
 * PHONE_STATE の並びから、不在着信かどうかを決める。
 *
 * - 同じ状態は 2 回届く (番号なし / 番号あり)。番号は後から来ても拾う
 * - 通話中の割り込み着信は RINGING → OFFHOOK と戻るので、不在にはならない
 * - 着信を拒否したときも RINGING → IDLE になり、不在と区別できない。気づかないより鳴る方を選ぶ
 */
fun onPhoneState(prev: CallRecord, state: PhoneState, number: String?, watchNow: Boolean): Pair<CallRecord, CallEffect> {
    val num = number?.takeIf { it.isNotBlank() }
    return when (state) {
        PhoneState.RINGING -> {
            val again = prev.state == PhoneState.RINGING
            CallRecord(
                PhoneState.RINGING,
                num ?: prev.number.takeIf { again },
                watchNow || (again && prev.watch),
            ) to CallEffect.YIELD_TO_CALL
        }
        PhoneState.OFFHOOK -> CallRecord(PhoneState.OFFHOOK) to CallEffect.CLEAR_ALARM
        PhoneState.IDLE -> {
            val missed = prev.state == PhoneState.RINGING && (prev.watch || watchNow)
            // START_ALARM では番号が要るので残す
            if (missed) CallRecord(PhoneState.IDLE, num ?: prev.number) to CallEffect.START_ALARM
            else CallRecord() to CallEffect.NONE
        }
    }
}
