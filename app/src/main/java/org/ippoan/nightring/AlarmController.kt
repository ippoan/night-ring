package org.ippoan.nightring

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import android.widget.Toast
import org.ippoan.nightring.core.AlarmPlan
import org.ippoan.nightring.core.AlarmStep
import org.ippoan.nightring.core.PhoneState

/** 警報の開始・停止・引っ込め。状態は Store にあり、プロセスが落ちても続きから鳴らせる。 */
object AlarmController {
    private const val RETRY_MS = 5_000L

    /** 全画面を出し終えた鳴動区間。同じ区間で何度も出さない。 */
    private var shownFor = 0L

    fun start(ctx: Context, number: String?, test: Boolean) {
        Log.i(TAG, "alarm start test=$test")
        Store(ctx).setAlarm(System.currentTimeMillis(), number, test)
        shownFor = 0
        resume(ctx)
    }

    fun currentStep(ctx: Context): AlarmStep {
        val store = Store(ctx)
        val now = System.currentTimeMillis()
        // 時計が大きく戻されたら、今始まったことにする
        if (store.alarmStartedAt > now) store.setAlarm(now, store.alarmNumber, store.alarmTest)
        return AlarmPlan.at(store.alarmStartedAt, now, store.continuousMinutes * 60_000L)
    }

    /** 警報中なら、今の区間に合わせて鳴らすか休むかする。 */
    fun resume(ctx: Context) {
        val store = Store(ctx)
        if (!store.alarmActive) return
        if (store.alarmSuspended) {
            // 着信の終わりを受け損ねたまま止まっているのを防ぐ
            if (CallHandler.currentState(ctx) != PhoneState.IDLE) return
            store.alarmSuspended = false
        }
        Notifications.ensureChannels(ctx)
        // サービスが起動できない・途中で落ちたときに備え、先に次の予約を入れる
        Timers.set(ctx, Timer.ALARM, System.currentTimeMillis() + RETRY_MS)
        val step = currentStep(ctx)
        if (step.sounding) showScreen(ctx, step) else Notifications.setAlarmSoundFallback(ctx, false)
        try {
            ctx.startForegroundService(Intent(ctx, AlarmService::class.java))
        } catch (e: RuntimeException) {
            Log.e(TAG, "alarm service not started", e)
            if (step.sounding) Notifications.setAlarmSoundFallback(ctx, true)
        }
    }

    private fun showScreen(ctx: Context, step: AlarmStep) {
        if (shownFor == step.untilMs) return
        shownFor = step.untilMs
        Notifications.alarmScreen(ctx, withSound = false)
        // 使用中の端末では全画面通知が小さな通知になる。許可があれば画面を直接開く
        val inUse = ctx.getSystemService(PowerManager::class.java).isInteractive &&
            !ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (inUse && Settings.canDrawOverlays(ctx)) {
            try {
                ctx.startActivity(AlarmActivity.intent(ctx))
            } catch (e: RuntimeException) {
                Log.w(TAG, "alarm screen not opened", e)
            }
        }
    }

    /** 再着信。電話アプリの画面と着信音を邪魔しない。 */
    fun suspend(ctx: Context) {
        val store = Store(ctx)
        if (!store.alarmActive) return
        store.alarmSuspended = true
        quiet(ctx, store)
    }

    fun stop(ctx: Context) {
        val store = Store(ctx)
        if (store.alarmActive) Log.i(TAG, "alarm stop")
        store.clearAlarm()
        quiet(ctx, store)
    }

    private fun quiet(ctx: Context, store: Store) {
        shownFor = 0
        Timers.cancel(ctx, Timer.ALARM)
        // サービスを止めた後では音量を変えられない (Android 17 以降)
        store.savedAlarmVolume?.let {
            try {
                ctx.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, it, 0)
            } catch (e: RuntimeException) {
                Log.w(TAG, "alarm volume not restored", e)
            }
        }
        store.savedAlarmVolume = null
        AlarmService.stop()
        AlarmActivity.close()
        Notifications.cancelAlarm(ctx)
    }

    /** 音を止めて、そのまま発信する。 */
    fun callBack(ctx: Context) {
        val store = Store(ctx)
        val number = store.alarmNumber
        val test = store.alarmTest
        stop(ctx)
        if (test) Toast.makeText(ctx, "テストなので発信しません", Toast.LENGTH_LONG).show()
        if (test || number == null) return
        val uri = Uri.fromParts("tel", number, null)
        try {
            if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                // ロック中でも発信できるよう、画面を開く ACTION_CALL ではなく直接頼む
                ctx.getSystemService(TelecomManager::class.java).placeCall(uri, null)
                return
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "placeCall failed", e)
        }
        try {
            ctx.startActivity(Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: RuntimeException) {
            Log.e(TAG, "dial failed", e)
        }
    }
}
