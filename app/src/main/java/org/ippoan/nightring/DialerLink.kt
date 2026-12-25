package org.ippoan.nightring

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.telephony.PhoneNumberUtils
import android.util.Log
import org.ippoan.nightdial.Dial
import org.ippoan.nightdial.DialClient
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress

/** 同じ Wi-Fi にいる発信係の登録と、発信の頼み。通信するので、画面のスレッドでは呼ばない。 */
object DialerLink {
    data class Result(val ok: Boolean, val message: String)

    private val NO_WIFI = Result(false, "Wi-Fi につながっていません。発信係と同じ Wi-Fi につないでください")

    fun register(ctx: Context, typed: String): Result {
        val code = Dial.normalizeCode(typed)
        val wifi = wifi(ctx) ?: return NO_WIFI
        val found = client(code, wifi).find(null, wifi.address)
            ?: return Result(false, "見つかりません。コードと、2 台が同じ Wi-Fi につながっているかを確かめてください")
        Store(ctx).setDialer(code, found.address, found.reply.name)
        return Result(true, "「${found.reply.name}」を登録しました" + if (found.reply.ok) "" else "\n\n${found.reply.error}")
    }

    fun dial(ctx: Context, number: String): Result {
        val store = Store(ctx)
        val code = store.dialerCode ?: return Result(false, "発信する携帯を、夜間着信アプリの「着信履歴から発信」で登録してください")
        if (!Dial.dialable(number)) return Result(false, "この番号には発信できません")
        val wifi = wifi(ctx) ?: return NO_WIFI
        val client = client(code, wifi)
        val found = client.find(store.dialerAddress, wifi.address)
            ?: return Result(false, "「${store.dialerName}」が見つかりません。同じ Wi-Fi につながっているか、発信係のアプリが動いているかを確かめてください")
        store.setDialer(code, found.address, found.reply.name)
        if (!found.reply.ok) return Result(false, found.reply.error)
        val reply = client.dial(found.address, number)
        return if (reply.ok) Result(true, "「${reply.name}」が ${pretty(number)} に発信しました") else Result(false, reply.error)
    }

    fun pretty(number: String): String = PhoneNumberUtils.formatNumber(number, "JP") ?: number

    class Wifi(val network: Network, val address: Inet4Address, val all: List<InetAddress>)

    /** Tailscale などの VPN や携帯回線ではなく、Wi-Fi そのもの。 */
    fun wifi(ctx: Context): Wifi? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        for (n in cm.allNetworks) {
            val c = cm.getNetworkCapabilities(n) ?: continue
            if (!c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            val all = cm.getLinkProperties(n)?.linkAddresses?.map { it.address } ?: continue
            return Wifi(n, all.firstNotNullOfOrNull { it as? Inet4Address } ?: continue, all)
        }
        return null
    }

    private fun client(code: String, wifi: Wifi) = DialClient(code) { socket ->
        try {
            wifi.network.bindSocket(socket)
        } catch (e: IOException) {
            // 迂回を許さない VPN の中。家の中の宛先なら、結ばなくても Wi-Fi へ出る
            Log.i(TAG, "bindSocket: $e")
        }
    }
}

/**
 * PC から adb で頼む口。`am broadcast -n org.ippoan.nightring/.DialReceiver --es number 0312345678`
 * 答えは result (1 = 発信した) と data (文面)。number が無ければ、登録した発信係の名前を答える。
 */
class DialReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val number = intent.getStringExtra("number")
        if (number == null) {
            val store = Store(context)
            return setResult(if (store.dialerCode != null) 1 else 0, store.dialerName, null)
        }
        val pending = goAsync()
        Thread {
            val result = try {
                DialerLink.dial(context, number)
            } catch (e: RuntimeException) {
                Log.e(TAG, "dialer", e)
                DialerLink.Result(false, "うまくいきませんでした (${e.javaClass.simpleName})")
            }
            pending.setResult(if (result.ok) 1 else 0, result.message, null)
            pending.finish()
        }.start()
    }
}
