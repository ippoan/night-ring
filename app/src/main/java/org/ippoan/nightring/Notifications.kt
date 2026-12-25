package org.ippoan.nightring

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri

object Notifications {
    const val ID_NIGHT_SERVICE = 1
    const val ID_ALARM_SERVICE = 2
    private const val ID_NIGHT = 3
    private const val ID_ALARM_SCREEN = 4
    private const val ID_UPDATE = 5
    const val ID_WIRELESS_SERVICE = 6

    private const val CH_STARTED = "night_started"
    private const val CH_WARNING = "night_warning"
    private const val CH_SERVICE = "service"
    private const val CH_ALARM = "alarm"
    private const val CH_ALARM_SOUND = "alarm_sound"
    private const val CH_UPDATE = "update_available"
    private const val CH_WIRELESS = "wireless"

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    fun ensureChannels(ctx: Context) {
        // 着信音と同じ経路で鳴らす。聞こえれば、着信音も鳴ると分かる
        val ring = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
        val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        val tone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val siren = Uri.parse("android.resource://${ctx.packageName}/${R.raw.siren}")
        fun channel(id: String, name: String, importance: Int, block: NotificationChannel.() -> Unit) =
            NotificationChannel(id, name, importance).apply(block)
        nm(ctx).deleteNotificationChannel("update") // 0.1.15 まで。重要度は後から上げられないので作り直した
        nm(ctx).createNotificationChannels(
            listOf(
                channel(CH_STARTED, "夜間モードの開始", NotificationManager.IMPORTANCE_DEFAULT) {
                    setSound(tone, ring); setBypassDnd(true)
                },
                channel(CH_WARNING, "夜間モードの警告", NotificationManager.IMPORTANCE_HIGH) {
                    setSound(tone, ring); enableVibration(true); setBypassDnd(true)
                },
                channel(CH_ALARM, "不在着信の警報", NotificationManager.IMPORTANCE_HIGH) {
                    setSound(null, null); setBypassDnd(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
                channel(CH_ALARM_SOUND, "不在着信の警報 (予備)", NotificationManager.IMPORTANCE_HIGH) {
                    setSound(siren, alarm); enableVibration(true); setBypassDnd(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
                channel(CH_SERVICE, "動作中の表示", NotificationManager.IMPORTANCE_LOW) { setShowBadge(false) },
                channel(CH_WIRELESS, "ワイヤレスデバッグの見張り", NotificationManager.IMPORTANCE_MIN) { setShowBadge(false) },
                channel(CH_UPDATE, "アプリの更新", NotificationManager.IMPORTANCE_DEFAULT) {},
            ),
        )
    }

    /** 利用者が警報の通知を切っていないか。 */
    fun alarmChannelsOk(ctx: Context): Boolean = listOf(CH_ALARM, CH_ALARM_SOUND).all {
        val ch = nm(ctx).getNotificationChannel(it)
        ch == null || ch.importance >= NotificationManager.IMPORTANCE_HIGH
    }

    fun openMain(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun action(ctx: Context, action: String, label: String) = Notification.Action.Builder(
        null, label,
        PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, ActionReceiver::class.java).setAction(action).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_IMMUTABLE,
        ),
    ).build()

    private fun builder(ctx: Context, channel: String, title: String, text: String) =
        Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_bell).setContentTitle(title).setContentText(text)

    // --- 夜間モード ---

    fun nightStarted(ctx: Context) = nm(ctx).notify(
        ID_NIGHT,
        builder(ctx, CH_STARTED, "今夜は鳴ります", "だれからの電話でも着信音を鳴らします")
            .setContentIntent(openMain(ctx)).setAutoCancel(true).build(),
    )

    fun nightWarning(ctx: Context, problems: String) {
        nm(ctx).cancel(ID_NIGHT) // 内容が変わったら鳴らし直す
        nm(ctx).notify(
            ID_NIGHT,
            builder(ctx, CH_WARNING, "今夜は気づけないおそれがあります", problems)
                .setStyle(Notification.BigTextStyle().bigText(problems))
                .setContentIntent(openMain(ctx)).build(),
        )
    }

    fun cancelNight(ctx: Context) = nm(ctx).cancel(ID_NIGHT)

    fun nightService(ctx: Context): Notification =
        builder(ctx, CH_SERVICE, "夜間モード中", "電話は全員鳴ります")
            .setContentIntent(openMain(ctx)).setOngoing(true)
            .addAction(action(ctx, ActionReceiver.NIGHT_OFF, "OFFにする")).build()

    // --- 警報 ---

    private fun alarmActions(ctx: Context, b: Notification.Builder, store: Store) = b.apply {
        if (store.alarmNumber != null || store.alarmTest) addAction(action(ctx, ActionReceiver.CALL_BACK, "折り返す"))
        addAction(action(ctx, ActionReceiver.STOP, "止める"))
    }

    private fun screenIntent(ctx: Context) =
        PendingIntent.getActivity(ctx, 0, AlarmActivity.intent(ctx), PendingIntent.FLAG_IMMUTABLE)

    fun alarmService(ctx: Context): Notification {
        val store = Store(ctx)
        val b = builder(ctx, CH_SERVICE, "止めるまで鳴らします", AlarmActivity.displayNumber(store))
            .setContentIntent(screenIntent(ctx)).setOngoing(true).setCategory(Notification.CATEGORY_ALARM)
        return alarmActions(ctx, b, store).build()
    }

    var alarmHasSound = false
        private set

    /** 全画面通知。withSound なら通知そのものがサイレンを鳴らし続ける (警報を開始できなかったとき)。 */
    fun alarmScreen(ctx: Context, withSound: Boolean) {
        val store = Store(ctx)
        val title = if (store.alarmTest) "テスト" else "出られなかった電話"
        val b = builder(ctx, if (withSound) CH_ALARM_SOUND else CH_ALARM, title, AlarmActivity.displayNumber(store))
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(screenIntent(ctx))
            .setFullScreenIntent(screenIntent(ctx), true)
            .setOngoing(true)
        val n = alarmActions(ctx, b, store).build()
        if (withSound) n.flags = n.flags or Notification.FLAG_INSISTENT
        alarmHasSound = withSound
        nm(ctx).cancel(ID_ALARM_SCREEN) // 更新では全画面が開き直さない
        nm(ctx).notify(ID_ALARM_SCREEN, n)
    }

    fun setAlarmSoundFallback(ctx: Context, on: Boolean) {
        if (on != alarmHasSound) {
            if (on) alarmScreen(ctx, withSound = true)
            else if (Store(ctx).run { alarmActive && !alarmSuspended }) alarmScreen(ctx, withSound = false)
            else cancelAlarm(ctx)
        }
    }

    fun cancelAlarm(ctx: Context) {
        alarmHasSound = false
        nm(ctx).cancel(ID_ALARM_SCREEN)
    }

    // --- ワイヤレスデバッグ ---

    fun wirelessService(ctx: Context): Notification =
        builder(ctx, CH_WIRELESS, "Wi-Fi を見張っています", "覚えた Wi-Fi でワイヤレスデバッグを入れます")
            .setContentIntent(openMain(ctx)).setOngoing(true).build()

    // --- 更新 ---

    fun update(ctx: Context, text: String, intent: PendingIntent) {
        ensureChannels(ctx)
        nm(ctx).notify(
            ID_UPDATE,
            builder(ctx, CH_UPDATE, "夜間着信の更新", text).setContentIntent(intent).setAutoCancel(true)
                .setOnlyAlertOnce(true).build(),
        )
    }
}
