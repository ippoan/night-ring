package org.ippoan.nightring

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.service.notification.Condition
import android.service.notification.ZenPolicy

/** 「おやすみ時間」のような、お気に入りの連絡先しか鳴らさない別のモードを始める (通し試験用)。 */
class OtherModeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val uri = Uri.parse("condition://org.ippoan.nightring/other")
        val policy = ZenPolicy.Builder().disallowAllSounds().allowAlarms(true).allowCalls(ZenPolicy.PEOPLE_TYPE_STARRED).build()
        val id = nm.addAutomaticZenRule(
            AutomaticZenRule(
                "bedtime", null, ComponentName(context, MainActivity::class.java), uri, policy,
                NotificationManager.INTERRUPTION_FILTER_PRIORITY, true,
            ),
        )
        nm.setAutomaticZenRuleState(id, Condition(uri, "bedtime", Condition.STATE_TRUE))
    }
}
