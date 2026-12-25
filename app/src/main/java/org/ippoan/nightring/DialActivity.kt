package org.ippoan.nightring

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.provider.CallLog
import android.telephony.PhoneNumberUtils
import android.text.InputType
import android.util.Log
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.ippoan.nightdial.Dial
import org.ippoan.nightdial.DialClient
import org.ippoan.nightring.core.CallRow
import org.ippoan.nightring.core.LoggedCall
import org.ippoan.nightring.core.callKind
import org.ippoan.nightring.core.callRows
import org.ippoan.nightring.core.callTime
import java.io.IOException
import java.net.Inet4Address
import java.time.ZoneId

/** この携帯の着信履歴から番号を選び、同じ Wi-Fi にいる「発信係」の携帯に発信してもらう。 */
class DialActivity : Activity() {
    private lateinit var store: Store
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
    }

    override fun onResume() {
        super.onResume()
        if (!busy) render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = render()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(48))
        }
        if (store.dialerCode == null) register(root) else history(root)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    // --- 登録 ---

    private fun register(root: LinearLayout) {
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        root.text("発信する携帯を登録", 22f, bold = true)
        root.text("発信する携帯に「発信係」アプリを入れ、出ている登録コードを入れてください。2 台を同じ Wi-Fi につないでおきます。")
        root.text(APK_URL, 13f).setTextIsSelectable(true)
        val input = EditText(this).apply {
            hint = "XXXX-XXXX-XXXX-XXXX"
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { v, _, _ -> submit(v.text.toString()); true }
        }
        root.addView(input)
        root.button("登録する") { submit(input.text.toString()) }
        input.requestFocus()
    }

    private fun submit(typed: String) {
        if (busy) return
        if (!Dial.validCode(typed)) return message("登録コードは 16 文字です。0・1・I・L・O・U は使いません")
        val code = Dial.normalizeCode(typed)
        work("発信係を探しています…") {
            val wifi = wifi() ?: return@work NO_WIFI
            val found = client(code, wifi).find(null, wifi.address)
                ?: return@work "見つかりません。コードと、2 台が同じ Wi-Fi につながっているかを確かめてください"
            store.setDialer(code, found.address, found.reply.name)
            "「${found.reply.name}」を登録しました" + if (found.reply.ok) "" else "\n\n${found.reply.error}"
        }
    }

    // --- 履歴 ---

    private fun history(root: LinearLayout) {
        root.text("着信履歴から発信", 22f, bold = true)
        root.text("押すと、確認のあと「${store.dialerName}」が発信します。この携帯からは発信しません。", 13f)
        if (checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            root.text("× 通話履歴の許可がありません", color = RED)
            root.button("許可する") { requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 0) }
        } else {
            val rows = callRows(calls())
            if (rows.isEmpty()) root.text("着信履歴はありません")
            val now = System.currentTimeMillis()
            for (row in rows) root.row(row, now)
        }
        root.button("発信する携帯を登録し直す") {
            AlertDialog.Builder(this).setMessage("「${store.dialerName}」の登録を消します。")
                .setPositiveButton("消す") { _, _ -> store.setDialer(null, null, ""); render() }
                .setNegativeButton("やめる", null).show()
        }
    }

    private fun LinearLayout.row(row: CallRow, now: Long) {
        val number = row.shown?.let(::pretty)
        val title = row.name ?: number ?: "番号なし (非通知など)"
        val kind = callKind(row.type) + if (row.count > 1) " ${row.count} 回" else ""
        val item = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        item.text(title, 18f, if (row.type == CallLog.Calls.MISSED_TYPE) RED else null, bold = true)
        item.text(
            listOfNotNull(number.takeIf { row.name != null }, callTime(row.atMs, now, ZoneId.systemDefault()), kind).joinToString(" ・ "), 13f,
        )
        if (row.number != null) {
            item.setOnClickListener {
                AlertDialog.Builder(this@DialActivity).setTitle(title)
                    .setMessage("${pretty(row.number)}\n「${store.dialerName}」から発信しますか?")
                    .setPositiveButton("発信する") { _, _ -> dial(row.number) }
                    .setNegativeButton("やめる", null).show()
            }
        }
        addView(item)
    }

    private fun calls(): List<LoggedCall> {
        val columns = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE)
        return try {
            contentResolver.query(
                CallLog.Calls.CONTENT_URI, columns,
                "${CallLog.Calls.TYPE} != ${CallLog.Calls.OUTGOING_TYPE}", null, "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                buildList { while (size < MAX && c.moveToNext()) add(LoggedCall(c.getString(0), c.getString(1), c.getInt(2), c.getLong(3))) }
            } ?: emptyList()
        } catch (e: RuntimeException) {
            Log.w(TAG, "call log", e)
            emptyList()
        }
    }

    private fun dial(number: String) {
        val code = store.dialerCode ?: return
        work("「${store.dialerName}」に頼んでいます…") {
            val wifi = wifi() ?: return@work NO_WIFI
            val client = client(code, wifi)
            val found = client.find(store.dialerAddress, wifi.address)
                ?: return@work "「${store.dialerName}」が見つかりません。同じ Wi-Fi につながっているか、発信係のアプリが動いているかを確かめてください"
            store.setDialer(code, found.address, found.reply.name)
            if (!found.reply.ok) return@work found.reply.error
            val reply = client.dial(found.address, number)
            if (reply.ok) "「${reply.name}」が ${pretty(number)} に発信しました" else reply.error
        }
    }

    // --- 通信 ---

    private class Wifi(val network: Network, val address: Inet4Address)

    /** Tailscale などの VPN や携帯回線ではなく、Wi-Fi そのもの。 */
    private fun wifi(): Wifi? {
        val cm = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        for (n in cm.allNetworks) {
            val c = cm.getNetworkCapabilities(n) ?: continue
            if (!c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            val address = cm.getLinkProperties(n)?.linkAddresses?.firstNotNullOfOrNull { it.address as? Inet4Address } ?: continue
            return Wifi(n, address)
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

    /** 裏で動かし、終わるまで他の操作をさせない。 */
    private fun work(title: String, block: () -> String) {
        if (busy) return
        busy = true
        val dialog = AlertDialog.Builder(this).setMessage(title).setCancelable(false).setPositiveButton("閉じる", null).show()
        val close = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        close.isEnabled = false
        Thread {
            val result = try {
                block()
            } catch (e: RuntimeException) {
                Log.e(TAG, "dialer", e)
                "うまくいきませんでした (${e.javaClass.simpleName})"
            }
            runOnUiThread {
                busy = false
                if (isDestroyed) return@runOnUiThread
                render()
                dialog.setMessage(result)
                close.isEnabled = true
            }
        }.start()
    }

    private fun message(s: String) {
        AlertDialog.Builder(this).setMessage(s).setPositiveButton("閉じる", null).show()
    }

    // --- 部品 ---

    private fun LinearLayout.text(s: String, size: Float = 16f, color: Int? = null, bold: Boolean = false) =
        TextView(context).apply {
            text = s; textSize = size
            color?.let { setTextColor(it) }
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
        }.also { addView(it) }

    private fun LinearLayout.button(s: String, onClick: () -> Unit) =
        addView(Button(context).apply { text = s; isAllCaps = false; setOnClickListener { onClick() } })

    companion object {
        private const val MAX = 200
        private const val NO_WIFI = "Wi-Fi につながっていません。発信係と同じ Wi-Fi につないでください"
        private const val APK_URL = "https://ippoan.github.io/night-ring/night-dialer.apk"
        private val RED = Color.rgb(211, 47, 47)

        private fun pretty(number: String): String = PhoneNumberUtils.formatNumber(number, "JP") ?: number
        fun intent(ctx: Context) = Intent(ctx, DialActivity::class.java)
    }
}
