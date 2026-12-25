package org.ippoan.nightring

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * 夜間中にバイブへ変えられたらすぐ戻すための見張り。着信の検知はしない。
 * RINGER_MODE_CHANGED は Manifest では受けられない。止まっていても 15 分ごとの予約と着信時の確認が補う。
 */
class NightService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable { NightController.sync(this) }
    private var lastStartId = 0
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // 続けて届くのでまとめる
            handler.removeCallbacks(check)
            handler.postDelayed(check, 500)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val filter = IntentFilter().apply {
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_POLICY_CHANGED)
        }
        registerReceiver(receiver, filter) // システムだけが送れるブロードキャスト
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        startForeground(Notifications.ID_NIGHT_SERVICE, Notifications.nightService(this))
        if (!NightController.isOn(this)) shutdown()
        return START_STICKY
    }

    private fun shutdown() {
        // 後から来た開始要求があれば止まらない (startForeground し損ねて落ちるのを避ける)
        if (stopSelfResult(lastStartId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        unregisterReceiver(receiver)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private var instance: NightService? = null

        fun start(ctx: Context) {
            if (instance != null) return
            try {
                ctx.startForegroundService(Intent(ctx, NightService::class.java))
            } catch (e: RuntimeException) { // バックグラウンドからの開始制限
                Log.w(TAG, "night service not started: $e")
            }
        }

        fun stop() {
            instance?.shutdown()
        }
    }
}
