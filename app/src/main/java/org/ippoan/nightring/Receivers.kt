package org.ippoan.nightring

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import android.util.Log
import org.ippoan.nightring.core.CallEffect
import org.ippoan.nightring.core.PhoneState
import org.ippoan.nightring.core.onPhoneState

class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> PhoneState.RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> PhoneState.OFFHOOK
            TelephonyManager.EXTRA_STATE_IDLE -> PhoneState.IDLE
            else -> return
        }
        @Suppress("DEPRECATION") // 代わりの CallScreeningService は、番号以外の役割まで持つことになる
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        if (CallHandler.live) CallHandler.onLateNumber(context, state, number)
        else CallHandler.onState(context, state, number)
    }
}

/**
 * 着信の状態は 2 経路で届く。
 * - NightService が動いている間は OS から直接 (live)。遅れも抜けもない
 * - 動いていなければ Manifest の PHONE_STATE。端末が混むと遅れ、途中の状態が抜けることがある
 *
 * live の間に遅れて届いた PHONE_STATE で判定すると、終わった着信をまた不在とみなすので、番号だけ使う。
 */
object CallHandler {
    private const val VERIFY_MS = 60_000L
    private const val LATE_MS = 60_000L

    var live = false

    fun onLateNumber(ctx: Context, state: PhoneState, number: String?) {
        if (state != PhoneState.RINGING || number.isNullOrBlank()) return
        val store = Store(ctx)
        val call = store.call
        if (call.state == PhoneState.RINGING && call.number == null) store.call = call.copy(number = number)
        if (store.alarmActive && !store.alarmTest && store.alarmNumber == null &&
            System.currentTimeMillis() - store.alarmStartedAt < LATE_MS
        ) {
            AlarmController.setNumber(ctx, number)
        }
    }

    fun onState(ctx: Context, state: PhoneState, number: String?) {
        val store = Store(ctx)
        val watch = NightController.isOn(ctx) || store.alarmActive
        val (next, effect) = onPhoneState(store.call, state, number, watch)
        store.call = next
        Log.i(TAG, "phone $state -> $effect")
        when (effect) {
            CallEffect.YIELD_TO_CALL -> {
                AlarmController.suspend(ctx)
                // 切れた知らせを取りこぼしたときの保険
                Timers.set(ctx, Timer.CALL_CHECK, System.currentTimeMillis() + VERIFY_MS)
            }
            CallEffect.CLEAR_ALARM -> AlarmController.stop(ctx)
            CallEffect.START_ALARM -> AlarmController.start(ctx, next.number, test = false)
            CallEffect.NONE -> Unit
        }
        if (state != PhoneState.RINGING) Timers.cancel(ctx, Timer.CALL_CHECK)
        // 着信時は鳴る状態か、終わった時は持ち越した夜間モード終了がないかを見る
        NightController.sync(ctx)
    }

    /** 「着信中」と保存したまま実際は終わっていたら、終わったものとして進める。 */
    fun verify(ctx: Context) {
        if (Store(ctx).call.state != PhoneState.RINGING) return
        when (currentState(ctx)) {
            null -> Unit
            PhoneState.RINGING -> Timers.set(ctx, Timer.CALL_CHECK, System.currentTimeMillis() + VERIFY_MS)
            PhoneState.OFFHOOK -> onState(ctx, PhoneState.OFFHOOK, null)
            PhoneState.IDLE -> onState(ctx, PhoneState.IDLE, null)
        }
    }

    /** 権限がなければ null。 */
    fun currentState(ctx: Context): PhoneState? = try {
        @Suppress("DEPRECATION")
        when (ctx.getSystemService(TelephonyManager::class.java).callState) {
            TelephonyManager.CALL_STATE_RINGING -> PhoneState.RINGING
            TelephonyManager.CALL_STATE_OFFHOOK -> PhoneState.OFFHOOK
            else -> PhoneState.IDLE
        }
    } catch (e: SecurityException) {
        null
    }
}

/** 再起動・時刻変更・アプリ更新・権限変更のあとに、予約と状態を入れ直す。 */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "system ${intent.action}")
        CallHandler.verify(context)
        NightController.sync(context)
        AlarmController.resume(context)
        UpdateJob.schedule(context)
        val booted = intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED || intent.action == Intent.ACTION_BOOT_COMPLETED
        WirelessController.start(context, forget = booted)
    }
}

/** 通知のボタン。 */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            STOP -> AlarmController.stop(context)
            CALL_BACK -> AlarmController.callBack(context)
            NIGHT_OFF -> NightController.setManual(context, false)
        }
    }

    companion object {
        const val STOP = "stop"
        const val CALL_BACK = "call_back"
        const val NIGHT_OFF = "night_off"
    }
}
