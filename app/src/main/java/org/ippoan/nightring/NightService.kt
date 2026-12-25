package org.ippoan.nightring

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.util.Log
import org.ippoan.nightring.core.PhoneState

/**
 * 着信モードと音量を変える場所であり、夜間中にバイブへ変えられたらすぐ戻す見張り。
 * 動いている間は着信も直接受けるが、これに頼らず、止まっていても Manifest の PHONE_STATE で受ける。
 * これらの変化は Manifest では受けられない。止まっていても 15 分ごとの予約と着信時の確認が補う。
 */
class NightService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable { NightController.sync(this) }
    private var lastStartId = 0
    /** おやすみモード中の着信モードの変化は、設定値でしか分からない。 */
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = checkSoon()
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = checkSoon()
    }

    /** 続けて届くのでまとめる。他のアプリと取り合いになっても、1 秒に 1 回までにとどめる。 */
    private fun checkSoon() {
        if (!handler.hasCallbacks(check)) handler.postDelayed(check, 1_000)
    }

    @Suppress("DEPRECATION") // 後継の TelephonyCallback では番号が分からない
    private val phoneListener = object : PhoneStateListener() {
        @Deprecated("TelephonyCallback")
        override fun onCallStateChanged(state: Int, phoneNumber: String?) {
            // 登録した直後にも今の状態が届くので、動いていない間の変化に追いつける
            CallHandler.live = true
            CallHandler.onState(
                this@NightService,
                when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> PhoneState.RINGING
                    TelephonyManager.CALL_STATE_OFFHOOK -> PhoneState.OFFHOOK
                    else -> PhoneState.IDLE
                },
                phoneNumber,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun listenPhone(events: Int) = try {
        getSystemService(TelephonyManager::class.java).listen(phoneListener, events)
    } catch (e: SecurityException) { // 電話の権限がない。Manifest の経路も届かないので、点検の警告に出る
        Log.w(TAG, "phone listener: $e")
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // 通知の種類が未登録のまま startForeground すると、アプリごと落ちる
        Notifications.ensureChannels(this)
        val filter = IntentFilter().apply {
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_POLICY_CHANGED)
        }
        contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.MODE_RINGER), false, observer)
        @Suppress("DEPRECATION")
        listenPhone(PhoneStateListener.LISTEN_CALL_STATE)
        registerReceiver(receiver, filter) // システムだけが送れるブロードキャスト
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        startForeground(Notifications.ID_NIGHT_SERVICE, Notifications.nightService(this))
        NightController.apply(this)
        return START_STICKY
    }

    private fun shutdown() {
        // 後から来た開始要求があれば止まらない (startForeground し損ねて落ちるのを避ける)
        if (stopSelfResult(lastStartId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        CallHandler.live = false
        @Suppress("DEPRECATION")
        listenPhone(PhoneStateListener.LISTEN_NONE)
        handler.removeCallbacks(check)
        contentResolver.unregisterContentObserver(observer)
        unregisterReceiver(receiver)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private var instance: NightService? = null

        /** @return これから起動して apply するなら true。もう動いている、または起動できなければ false */
        fun start(ctx: Context): Boolean {
            if (instance != null) return false
            return try {
                ctx.startForegroundService(Intent(ctx, NightService::class.java))
                true
            } catch (e: RuntimeException) { // バックグラウンドからの開始制限
                Log.w(TAG, "night service not started: $e")
                false
            }
        }

        fun stop() {
            instance?.shutdown()
        }
    }
}
