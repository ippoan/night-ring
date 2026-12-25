package org.ippoan.nightring

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * 自動切替が ON の間だけ、Wi-Fi の接続と切断を見張る。
 * PendingIntent で受ける方法は一度知らせると登録が消え、つなぎ直しに気づけないので使わない。
 */
class WirelessService : Service() {
    private var lastStartId = 0
    private val callback = object : ConnectivityManager.NetworkCallback() {
        private var seen: Pair<Network, String>? = null

        // つながった直後は名前が読めないことがある。電波の強さが変わるたびに呼ばれるので、読めた時に 1 回だけ進む
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val ssid = WirelessController.currentSsid(this@WirelessService) ?: return
            if (seen == network to ssid) return
            seen = network to ssid
            WirelessController.sync(this@WirelessService, network.networkHandle)
        }

        override fun onLost(network: Network) {
            if (seen?.first != network) return
            seen = null
            WirelessController.lost(this@WirelessService)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Notifications.ensureChannels(this)
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            callback, Handler(Looper.getMainLooper()),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        startForeground(Notifications.ID_WIRELESS_SERVICE, Notifications.wirelessService(this))
        if (!Store(this).wirelessAuto) shutdown()
        return START_STICKY
    }

    private fun shutdown() {
        if (stopSelfResult(lastStartId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private var instance: WirelessService? = null

        fun start(ctx: Context) {
            if (instance != null) return
            try {
                ctx.startForegroundService(Intent(ctx, WirelessService::class.java))
            } catch (e: RuntimeException) { // バックグラウンドからの開始制限
                Log.w(TAG, "wireless service not started: $e")
            }
        }

        fun stop() {
            instance?.shutdown()
        }
    }
}
