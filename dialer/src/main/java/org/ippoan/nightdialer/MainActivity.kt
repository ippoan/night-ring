package org.ippoan.nightdialer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import android.provider.Settings.ACTION_SETTINGS
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.ippoan.nightdial.Dial

class MainActivity : Activity() {
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scroll = ScrollView(this)
        setContentView(scroll)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(DialService.PERMISSIONS + Manifest.permission.POST_NOTIFICATIONS, 0)
        else if (!DialService.canCall(this)) requestPermissions(DialService.PERMISSIONS, 0)
    }

    override fun onResume() {
        super.onResume()
        DialService.start(this)
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = render()

    private fun render() {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(48))
        }
        fun text(s: String, size: Float = 16f, color: Int? = null, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size
            color?.let { setTextColor(it) }
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, dp(6))
        }.also { root.addView(it) }
        fun button(s: String, onClick: () -> Unit) =
            root.addView(Button(this).apply { text = s; isAllCaps = false; setOnClickListener { onClick() } })

        val pkg = Uri.parse("package:$packageName")
        val canCall = DialService.canCall(this)
        val awake = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        if (canCall && awake) text("発信の頼みを待っています", 22f, GREEN, bold = true)
        else text("設定が残っています", 22f, RED, bold = true)
        if (!canCall) {
            text("× 電話の許可がありません", color = RED)
            button("電話を許可する") {
                // 断られた後は、設定の画面でしか許可できない
                if (DialService.PERMISSIONS.any(::shouldShowRequestPermissionRationale)) requestPermissions(DialService.PERMISSIONS, 0)
                else open(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
            }
        }
        if (!awake) {
            text("× 画面を消すと、頼みに気づけないことがあります", color = RED)
            button("電池の最適化から外す") { open(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)) }
        }

        val code = Settings(this).code
        text("登録用の QR", 18f, bold = true)
        root.addView(ImageView(this).apply {
            setImageBitmap(qr(Dial.qrText(code), dp(220)))
            contentDescription = "登録用の QR コード"
        }, LinearLayout.LayoutParams(dp(220), dp(220)))
        text(Dial.showCode(code), 18f, bold = true).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextIsSelectable(true)
        }
        text("「夜間着信」アプリの「着信履歴から発信」→「QR を読み取る」で読んでください。読めないときは、上の 16 文字を入れます。この QR かコードを知っている人は、同じ Wi-Fi からこの携帯で電話をかけられます。")
        button("コードを作り直す") {
            AlertDialog.Builder(this).setMessage("今のコードは使えなくなり、頼む側で登録し直しになります。")
                .setPositiveButton("作り直す") { _, _ -> Settings(this).renew(); render() }
                .setNegativeButton("やめる", null).show()
        }
        text("・頼む側と同じ Wi-Fi につないでおいてください\n・再起動したら、一度画面のロックを解除してください\n・メーカー独自の省電力がある機種では、このアプリを対象から外してください", 13f)
        text("今の版 ${BuildConfig.VERSION_NAME} (自動では更新しません)", 13f)
        button("新しい版をダウンロード") { open(Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL))) }
        scroll.removeAllViews()
        scroll.addView(root)
    }

    /** 暗い配色の画面でも読めるよう、白い余白ごと描く。 */
    private fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size) { if (m.get(it % size, it / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
    }

    private fun open(intent: Intent) = try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        startActivity(Intent(ACTION_SETTINGS))
    }

    private companion object {
        const val APK_URL = "https://ippoan.github.io/night-ring/night-dialer.apk"
        val GREEN = Color.rgb(46, 125, 50)
        val RED = Color.rgb(211, 47, 47)
    }
}
