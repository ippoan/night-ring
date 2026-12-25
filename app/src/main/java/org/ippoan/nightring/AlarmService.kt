package org.ippoan.nightring

import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import java.io.IOException

/** 警報音とバイブを出し続ける。鳴らすか休むかは AlarmPlan が決める。 */
class AlarmService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val tickAgain = Runnable { tick() }
    private var lastStartId = 0
    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var sounding = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        // 通知の種類が未登録のまま startForeground すると、アプリごと落ちる
        Notifications.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        startForeground(Notifications.ID_ALARM_SERVICE, Notifications.alarmService(this))
        tick()
        return START_STICKY
    }

    private fun tick() {
        handler.removeCallbacks(tickAgain)
        val store = Store(this)
        if (!store.alarmActive || store.alarmSuspended) return shutdown()
        val now = System.currentTimeMillis()
        val step = AlarmController.currentStep(this)
        if (step.sounding) {
            // 落ちて OS に起動し直されたときは、画面も出し直す
            AlarmController.showScreen(this, step)
            sound(store)
            handler.postDelayed(tickAgain, (step.untilMs - now).coerceIn(100, TICK_MS))
            // プロセスごと落ちても 1 分以内に鳴り直す
            Timers.set(this, Timer.ALARM, minOf(step.untilMs, now + BACKUP_MS))
        } else {
            silence()
            Timers.set(this, Timer.ALARM, step.untilMs)
        }
    }

    private fun sound(store: Store) {
        val am = getSystemService(AudioManager::class.java)
        if (!sounding) {
            sounding = true
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nightring:alarm")
                .apply { setReferenceCounted(false); acquire(2 * 60 * 60_000L) }
            if (store.savedAlarmVolume == null) store.savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            try {
                am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            } catch (e: RuntimeException) {
                Log.w(TAG, "alarm volume not raised", e)
            }
            @Suppress("DEPRECATION") // AudioAttributes 版は minSdk 29 から全部で使える
            getSystemService(Vibrator::class.java)
                .vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0), ATTRIBUTES)
        }
        if (player?.isPlaying != true) {
            player?.release()
            player = createPlayer()
            // 音が出せないときは、鳴り続ける通知で代える
            Notifications.setAlarmSoundFallback(this, player == null)
        }
    }

    private fun createPlayer(): MediaPlayer? {
        val mp = MediaPlayer()
        return try {
            mp.setAudioAttributes(ATTRIBUTES)
            resources.openRawResourceFd(R.raw.siren).use { mp.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            mp.isLooping = true
            mp.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "player error $what/$extra")
                player?.release()
                player = null
                handler.removeCallbacks(tickAgain)
                handler.postDelayed(tickAgain, 1_000)
                true
            }
            mp.prepare()
            mp.start()
            Log.i(TAG, "siren playing")
            mp
        } catch (e: IOException) {
            Log.e(TAG, "siren failed", e); mp.release(); null
        } catch (e: RuntimeException) {
            Log.e(TAG, "siren failed", e); mp.release(); null
        }
    }

    private fun silence() {
        if (sounding) Log.i(TAG, "siren silent")
        sounding = false
        player?.release()
        player = null
        getSystemService(Vibrator::class.java).cancel()
        Notifications.setAlarmSoundFallback(this, false)
        wakeLock?.release()
        wakeLock = null
    }

    private fun shutdown() {
        handler.removeCallbacks(tickAgain)
        silence()
        if (stopSelfResult(lastStartId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickAgain)
        silence()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TICK_MS = 3_000L
        private const val BACKUP_MS = 60_000L
        private val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        private var instance: AlarmService? = null

        /** 開始要求が処理される前なら何もしない。その要求が Store を見て自分で止まる。 */
        fun stop() {
            instance?.shutdown()
        }
    }
}
