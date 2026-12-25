package org.ippoan.nightring

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

const val TAG = "NightRing"

/** 正確な時刻に起こす予約。同じ種類は常に 1 件だけで、入れ直すと上書きになる。 */
enum class Timer { NIGHT, CALL_CHECK, ALARM, TEST, WIRELESS }

object Timers {
    private fun pending(ctx: Context, timer: Timer) = PendingIntent.getBroadcast(
        ctx, timer.ordinal,
        Intent(ctx, TimerReceiver::class.java).setAction(timer.name).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun canExact(ctx: Context) =
        Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun set(ctx: Context, timer: Timer, atMs: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx, timer)
        when {
            !canExact(ctx) -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
            // 目覚まし扱いは Doze 中の回数制限 (約 9 分に 1 回) を受けない
            timer == Timer.ALARM || timer == Timer.TEST ->
                am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, Notifications.openMain(ctx)), pi)
            else -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
        }
    }

    fun cancel(ctx: Context, timer: Timer) =
        ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx, timer))
}

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val timer = Timer.entries.find { it.name == intent.action } ?: return
        Log.i(TAG, "timer $timer")
        when (timer) {
            Timer.NIGHT -> NightController.sync(context)
            Timer.CALL_CHECK -> CallHandler.verify(context)
            Timer.ALARM -> AlarmController.resume(context)
            Timer.WIRELESS -> WirelessController.sync(context, null)
            Timer.TEST -> AlarmController.start(context, null, test = true)
        }
    }
}
