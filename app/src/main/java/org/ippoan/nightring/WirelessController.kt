package org.ippoan.nightring

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.ippoan.nightring.core.WirelessAction
import org.ippoan.nightring.core.cleanSsid
import org.ippoan.nightring.core.decideWireless
import org.ippoan.nightring.core.wantWireless
import java.time.ZoneId

/**
 * 覚えた Wi-Fi でワイヤレスデバッグを入れる。
 *
 * 画面から許可できない WRITE_SECURE_SETTINGS が要る (PC から pm grant を一度だけ)。
 * Wi-Fi が切れると OS が自分で切る。つないだことのないアクセスポイントでは、OS が一度だけ確認を出す。
 */
object WirelessController {
    const val GRANT_COMMAND =
        "adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS"
    private const val SETTING = "adb_wifi_enabled"

    val supported = Build.VERSION.SDK_INT >= 30

    fun granted(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun isOn(ctx: Context) = Settings.Global.getInt(ctx.contentResolver, SETTING, 0) == 1

    /** 手動の切り替え。次に Wi-Fi か時間帯が変わるまで保つ。 */
    fun setManual(ctx: Context, on: Boolean) {
        Store(ctx).wirelessByUs = false
        put(ctx, on)
    }

    private fun put(ctx: Context, on: Boolean): Boolean = try {
        Settings.Global.putInt(ctx.contentResolver, SETTING, if (on) 1 else 0)
        Log.i(TAG, "wireless debugging $on")
        true
    } catch (e: SecurityException) {
        Log.w(TAG, "wireless debugging not changed: $e")
        false
    }

    /** 位置情報の許可がない、位置情報がオフ、Wi-Fi 未接続なら null。 */
    fun currentSsid(ctx: Context): String? = try {
        @Suppress("DEPRECATION") // 後継は常駐のコールバックでしか読めない
        cleanSsid(ctx.getSystemService(WifiManager::class.java).connectionInfo?.ssid)
    } catch (e: SecurityException) {
        null
    }

    private fun networkIntent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, WifiReceiver::class.java),
        // OS が Network を書き足す
        PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
    )

    /**
     * Wi-Fi の見張りを登録し直し、今の状態に合わせる。登録は再起動で消える。
     * @param forget 前の判断を忘れ、設定を変えた直後のように改めて判断する
     */
    fun start(ctx: Context, forget: Boolean) {
        if (!supported) return
        val store = Store(ctx)
        if (forget) store.wirelessKey = null
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        try {
            if (store.wirelessAuto) {
                cm.registerNetworkCallback(
                    NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), networkIntent(ctx),
                )
            } else {
                cm.unregisterNetworkCallback(networkIntent(ctx))
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "wifi watch: $e")
        }
        sync(ctx, null)
    }

    /** @param connection 新しくつながった Wi-Fi の番号。時刻や設定の変化で呼ぶなら null */
    fun sync(ctx: Context, connection: Long?) {
        val store = Store(ctx)
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val window = store.wirelessWindow.takeIf { it.auto }
        val next = if (store.wirelessAuto) window?.nextBoundary(now, zone) else null
        if (next == null) Timers.cancel(ctx, Timer.WIRELESS) else Timers.set(ctx, Timer.WIRELESS, next)
        if (!store.wirelessAuto || !granted(ctx)) return
        if (connection != null) store.wirelessConnection = connection
        val want = wantWireless(currentSsid(ctx), store.wirelessNetworks, window, now, zone)
        val (key, action) = decideWireless(store.wirelessConnection, want, store.wirelessKey, store.wirelessByUs)
        store.wirelessKey = key
        when (action) {
            WirelessAction.NONE -> Unit
            WirelessAction.TURN_ON -> if (!isOn(ctx)) store.wirelessByUs = put(ctx, true)
            WirelessAction.TURN_OFF -> { put(ctx, false); store.wirelessByUs = false }
        }
        WirelessTileService.refresh(ctx)
    }
}

class WifiReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        @Suppress("DEPRECATION")
        val network = intent.getParcelableExtra<Network>(ConnectivityManager.EXTRA_NETWORK)
        WirelessController.sync(context, network?.networkHandle)
    }
}
