package org.ippoan.nightring

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import org.ippoan.nightring.core.WirelessAction
import org.ippoan.nightring.core.cleanSsid
import org.ippoan.nightring.core.decideWireless
import org.ippoan.nightring.core.wantWireless
import org.ippoan.nightring.core.wantedByKey
import java.time.ZoneId

/**
 * 覚えた Wi-Fi でワイヤレスデバッグを入れる。
 *
 * 画面から許可できない WRITE_SECURE_SETTINGS が要る (PC から pm grant を一度だけ)。
 * つないだことのないアクセスポイントでは、OS が一度だけ確認を出す。
 */
object WirelessController {
    const val GRANT_COMMAND =
        "adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS"
    private const val SETTING = "adb_wifi_enabled"

    val supported = Build.VERSION.SDK_INT >= 30

    fun granted(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun isOn(ctx: Context) = Settings.Global.getInt(ctx.contentResolver, SETTING, 0) == 1

    /**
     * 設定の画面・OS の確認・自動切替など、どこで変わっても知らせる。
     * @return 見るのをやめる操作
     */
    fun observe(ctx: Context, onChange: () -> Unit): () -> Unit {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                WirelessProbe.check(ctx)
                onChange()
            }
        }
        ctx.contentResolver.registerContentObserver(Settings.Global.getUriFor(SETTING), false, observer)
        WirelessProbe.listeners.add(onChange)
        WirelessProbe.check(ctx)
        return {
            ctx.contentResolver.unregisterContentObserver(observer)
            WirelessProbe.listeners.remove(onChange)
        }
    }

    /**
     * 手動の切り替え。次に Wi-Fi か時間帯が変わるまで保つ。
     * 自動で入れる条件の中で入れたものは自動と同じ扱いにし、条件を外れたら切る。
     */
    fun setManual(ctx: Context, on: Boolean) {
        val store = Store(ctx)
        store.wirelessByUs = on && store.wirelessAuto && wantedByKey(store.wirelessKey)
        put(ctx, on)
    }

    /** 前に自動で入れ直した接続。直らないものを、何度も入れ直さない */
    private var revivedFor = -1L

    /** 待ち受けの止まったワイヤレスデバッグを、自動で入れる条件の中なら、つながるたびに 1 回だけ入れ直す。 */
    fun revive(ctx: Context) {
        val store = Store(ctx)
        if (!store.wirelessAuto || !wantedByKey(store.wirelessKey) || revivedFor == store.wirelessConnection) return
        revivedFor = store.wirelessConnection
        restart(ctx)
    }

    /** 切って、入れ直す。 */
    fun restart(ctx: Context) {
        Log.i(TAG, "wireless debugging restart")
        if (!put(ctx, false)) return
        Handler(Looper.getMainLooper()).postDelayed({
            setManual(ctx, true)
            WirelessProbe.check(ctx, 5_000)
        }, 2_000)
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

    /**
     * 見張りを始めるか止めるかして、今の状態に合わせる。
     * @param forget 前の判断を忘れ、設定を変えた直後のように改めて判断する
     */
    fun start(ctx: Context, forget: Boolean) {
        if (!supported) return
        val store = Store(ctx)
        if (forget) store.wirelessKey = null
        if (store.wirelessAuto && granted(ctx)) WirelessService.start(ctx) else WirelessService.stop()
        sync(ctx, null)
    }

    /**
     * Wi-Fi が切れた。自動で入れたものは切り、次の接続で改めて判断する。
     * Android 16 までは OS が切るが、17 は設定を ON のまま残すので、知らない Wi-Fi へ持ち越さないようにする。
     */
    fun lost(ctx: Context) {
        val store = Store(ctx)
        if (store.wirelessByUs && isOn(ctx)) put(ctx, false)
        store.wirelessKey = null
        store.wirelessConnection = 0
        store.wirelessByUs = false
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
            WirelessAction.TURN_ON -> store.wirelessByUs = isOn(ctx) || put(ctx, true)
            WirelessAction.TURN_OFF -> { put(ctx, false); store.wirelessByUs = false }
        }
        WirelessTileService.refresh(ctx)
        if (connection != null) WirelessProbe.check(ctx, 10_000)
    }
}
