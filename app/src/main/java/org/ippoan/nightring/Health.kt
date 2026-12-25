package org.ippoan.nightring

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** @param required 欠けると気づけないおそれがあるもの。夜間開始時に警告する */
class HealthItem(
    val title: String,
    val detail: String,
    val ok: Boolean,
    val required: Boolean = true,
    val permission: String? = null,
    val settings: Intent? = null,
)

object Health {
    fun items(ctx: Context): List<HealthItem> {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val pkg = Uri.parse("package:${ctx.packageName}")
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        val notificationSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return buildList {
            add(HealthItem("電話の状態", "着信と、出られなかったことを知るため", granted(Manifest.permission.READ_PHONE_STATE),
                permission = Manifest.permission.READ_PHONE_STATE, settings = details))
            add(HealthItem("通話履歴", "かけてきた番号を表示するため", granted(Manifest.permission.READ_CALL_LOG),
                permission = Manifest.permission.READ_CALL_LOG, settings = details))
            add(HealthItem("電話の発信", "「折り返す」で発信するため", granted(Manifest.permission.CALL_PHONE),
                permission = Manifest.permission.CALL_PHONE, settings = details))
            add(HealthItem("通知", "警報の画面を出すため", nm.areNotificationsEnabled() && Notifications.alarmChannelsOk(ctx),
                permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
                settings = notificationSettings))
            add(HealthItem("おやすみモードの操作", "電話だけを鳴らすため", nm.isNotificationPolicyAccessGranted,
                settings = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)))
            if (Build.VERSION.SDK_INT >= 34) {
                add(HealthItem("全画面の表示", "ロック中に警報の画面を出すため", nm.canUseFullScreenIntent(),
                    settings = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg)))
            }
            if (Build.VERSION.SDK_INT >= 31) {
                add(HealthItem("正確な時刻の予約", "時間どおりに切り替えるため", Timers.canExact(ctx),
                    settings = if (Build.VERSION.SDK_INT < 33) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg) else details))
            }
            add(HealthItem("電池の最適化から除外", "寝ている間に止められないため",
                ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
                settings = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)))
            if (Build.VERSION.SDK_INT >= 30) {
                add(HealthItem("未使用アプリの自動停止をオフ",
                    "開かない日が続くと権限が消えるため。アプリ情報の「使用していないアプリを管理する」などをオフ",
                    ctx.packageManager.isAutoRevokeWhitelisted, settings = details))
            }
            add(HealthItem("他のアプリの上に表示", "警報の画面を確実に出すため", Settings.canDrawOverlays(ctx),
                settings = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)))
            add(HealthItem("アプリのインストール", "自動更新のため", ctx.packageManager.canRequestPackageInstalls(),
                required = false, settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkg)))
        }
    }

    /** 夜間モード中に、実際に電話が鳴る状態になっているか。設定した値ではなく端末の今の値を見る。 */
    fun ringProblems(ctx: Context): List<String> = buildList {
        val am = ctx.getSystemService(AudioManager::class.java)
        if (NightController.ringerMode(ctx) != AudioManager.RINGER_MODE_NORMAL) add("バイブを解除できませんでした")
        else if (am.getStreamVolume(AudioManager.STREAM_RING) == 0) add("着信音量が 0 です")
        if (!dndAllowsAllCalls(ctx)) add("別のおやすみモードが電話を止めています")
        if (Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0) add("機内モードです")
    }

    /** 有効なおやすみモードをすべて合わせた結果 (Android 11 以降) が、だれからの電話も通すか。 */
    fun dndAllowsAllCalls(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val filter = nm.currentInterruptionFilter
        if (NightController.blocksCalls(filter)) return false
        if (filter != NotificationManager.INTERRUPTION_FILTER_PRIORITY || !nm.isNotificationPolicyAccessGranted) return true
        return NightController.allowsAllCalls(
            if (Build.VERSION.SDK_INT >= 30) nm.consolidatedNotificationPolicy else nm.notificationPolicy,
        )
    }

    /** メーカー独自の省電力。OS から状態を読めないので、文章で案内する。 */
    fun makerAdvice(): String {
        val m = Build.MANUFACTURER.lowercase()
        val steps = when {
            m == "samsung" -> "設定 → バッテリー → バックグラウンドでの使用を制限 → 「スリープ状態にしないアプリ」に追加"
            m in listOf("xiaomi", "redmi", "poco") ->
                "アプリ情報 → 「自動起動」をオン、バッテリーセーバーを「制限なし」、その他の権限の「ロック画面に表示」「バックグラウンドで表示」を許可"
            m in listOf("oppo", "realme", "oneplus") ->
                "アプリ情報 → バッテリー使用量 → 「バックグラウンド動作」「自動起動」を許可"
            m in listOf("huawei", "honor") -> "設定 → バッテリー → アプリ起動 → 手動で管理にして、3 つともオン"
            m == "vivo" -> "設定 → バッテリー → バックグラウンドの消費電力 → 許可"
            m == "sony" -> "設定 → バッテリー → STAMINA モードの対象から外す"
            m == "sharp" -> "設定 → バッテリー → 長エネスイッチと「電池の最適化」の対象から外す"
            m == "google" -> "Pixel は独自の制限なし。アプリ情報 → アプリのバッテリー使用量を「制限なし」に"
            else -> "設定の電池・省電力の項目で、このアプリを制限の対象から外す"
        }
        return "この端末 (${Build.MANUFACTURER} ${Build.MODEL}):\n$steps\n\n項目名は機種や版で変わります。"
    }
}
