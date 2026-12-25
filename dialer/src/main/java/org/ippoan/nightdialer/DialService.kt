package org.ippoan.nightdialer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import org.ippoan.nightdial.Dial
import org.json.JSONObject
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

const val TAG = "NightDialer"

/** 同じ Wi-Fi の夜間着信アプリや PC からの頼みを待ち、この携帯で発信する。 */
class DialService : Service() {
    private lateinit var wifiLock: WifiManager.WifiLock
    @Volatile private var stopped = false
    @Volatile private var server: ServerSocket? = null
    // 黙ってつなぎ続ける相手がいても、詰まらせない
    private val workers = ThreadPoolExecutor(0, 8, 10, TimeUnit.SECONDS, SynchronousQueue())

    override fun onCreate() {
        super.onCreate()
        startForeground(1, notification())
        @Suppress("DEPRECATION") // 画面を消しても Wi-Fi を切らせない。新しい版では効かないが害もない
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL, TAG).apply { setReferenceCounted(false); acquire() }
        Thread(::listen, "listen").start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        stopped = true
        try { server?.close() } catch (e: IOException) { Log.w(TAG, "close: $e") }
        workers.shutdown()
        wifiLock.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun listen() {
        while (!stopped) {
            try {
                ServerSocket(Dial.PORT).use { s ->
                    server = s
                    Log.i(TAG, "listening")
                    while (!stopped) accept(s.accept())
                }
            } catch (e: IOException) {
                if (!stopped) { Log.w(TAG, "listen: $e"); SystemClock.sleep(5_000) }
            }
        }
    }

    private fun accept(socket: Socket) {
        // 携帯回線の側からは受けない
        val from = socket.inetAddress
        if (!from.isSiteLocalAddress && !from.isLoopbackAddress) return socket.close()
        try {
            workers.execute { talk(socket) }
        } catch (e: RejectedExecutionException) {
            socket.close()
        }
    }

    private fun talk(socket: Socket) {
        val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:talk")
        awake.acquire(20_000)
        try {
            socket.use {
                it.soTimeout = 5_000
                Dial.serve(it.getInputStream(), it.getOutputStream(), Settings(this).code, ::handle)
            }
        } catch (e: IOException) {
            Log.i(TAG, "talk: $e")
        } finally {
            if (awake.isHeld) awake.release()
        }
    }

    private fun handle(request: JSONObject): Dial.Reply {
        val error = when (request.optString("op")) {
            "hello" -> if (canCall(this)) null else NO_PERMISSION
            "dial" -> dial(request.optString("number"))
            else -> "発信係が古いので、新しい版を入れてください"
        }
        Log.i(TAG, "${request.optString("op")} -> ${error ?: "ok"}")
        return Dial.Reply(error == null, Build.MODEL, error ?: "")
    }

    /** @return 発信できなかった理由 */
    @Synchronized
    private fun dial(number: String): String? {
        if (!Dial.dialable(number)) return "この番号には発信できません"
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED || !canCall(this)) return NO_PERMISSION
        if (inCall()) return "発信係の携帯は通話中です"
        try {
            getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), null)
        } catch (e: RuntimeException) {
            Log.e(TAG, "placeCall failed", e)
            return "発信できませんでした (${e.javaClass.simpleName})"
        }
        // 頼んだだけでは発信したことにならない (SIM の選択待ち・機内モードなど)
        val end = SystemClock.elapsedRealtime() + START_MS
        while (SystemClock.elapsedRealtime() < end) {
            if (inCall()) return null
            SystemClock.sleep(200)
        }
        return "発信が始まりません。発信係の携帯の画面 (SIM の選択など) を確かめてください"
    }

    private fun inCall(): Boolean = try {
        @Suppress("DEPRECATION")
        getSystemService(TelephonyManager::class.java).callState != TelephonyManager.CALL_STATE_IDLE
    } catch (e: SecurityException) {
        false
    }

    private fun notification(): Notification {
        val channel = NotificationChannel("wait", "待ち受け中の表示", NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        return Notification.Builder(this, channel.id).setSmallIcon(R.drawable.ic_call)
            .setContentTitle("発信の頼みを待っています").setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    companion object {
        private const val START_MS = 8_000L
        private const val NO_PERMISSION = "発信係のアプリで、電話の許可をしてください"

        /** READ_PHONE_STATE は、通話中かを見るのに要る */
        fun canCall(ctx: Context) = PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        val PERMISSIONS = arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, DialService::class.java))
            } catch (e: RuntimeException) { // バックグラウンドからの開始制限
                Log.w(TAG, "not started: $e")
            }
        }
    }
}

/** 再起動とアプリの更新のあとに、待ち受けを始め直す。 */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = DialService.start(context)
}
