package org.ippoan.nightring

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.telephony.PhoneNumberUtils
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** ロック中でも出る全画面。着信が切れた後だけ開く。 */
class AlarmActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 33) {
            // 戻るでは閉じない。止めるか折り返すかだけ
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {}
        }
        current = this
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        render()
    }

    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        visible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        current = this
        val store = Store(this)
        // 開くまでの間に止められた・再着信した
        if (!store.alarmActive || store.alarmSuspended) finishAndRemoveTask() else render()
    }

    @Deprecated("Android 12 以前の戻るボタン")
    @Suppress("OVERRIDE_DEPRECATION", "MissingSuperCall", "GestureBackNavigation")
    override fun onBackPressed() = Unit

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    private fun render() {
        val store = Store(this)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(32), dp(20), dp(32))
        }
        fun text(s: String, size: Float, bold: Boolean = false) = root.addView(
            TextView(this).apply {
                text = s; textSize = size; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                if (bold) typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(6), 0, dp(6))
            },
        )
        fun button(s: String, color: Int, weight: Float, onClick: () -> Unit) = root.addView(
            Button(this).apply {
                text = s; textSize = 36f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
                backgroundTintList = android.content.res.ColorStateList.valueOf(color)
                setOnClickListener { onClick() }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, weight).apply { topMargin = dp(16) },
        )
        val time = SimpleDateFormat("H:mm", Locale.JAPAN).format(Date(store.alarmStartedAt))
        text(if (store.alarmTest) "テスト" else "$time に出られなかった電話", 22f)
        text(displayNumber(store), 40f, bold = true)
        if (store.alarmNumber != null || store.alarmTest) {
            button("折り返す", 0xFF2E7D32.toInt(), 3f) { AlarmController.callBack(this) }
        }
        button("止める", 0xFF212121.toInt(), 3f) { AlarmController.stop(this) }
        setContentView(root)
    }

    companion object {
        private var current: AlarmActivity? = null
        var visible = false
            private set

        fun close() {
            current?.finishAndRemoveTask()
        }

        fun refresh() {
            current?.render()
        }

        fun intent(ctx: Context): Intent = Intent(ctx, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        fun displayNumber(store: Store): String = when {
            store.alarmTest -> "03-0000-0000"
            else -> store.alarmNumber?.let { PhoneNumberUtils.formatNumber(it, "JP") ?: it } ?: "番号不明"
        }
    }
}
