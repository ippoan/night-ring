package org.ippoan.nightring

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.app.NotificationManager.Policy
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import android.util.Log
import org.ippoan.nightring.core.ManualSwitch
import org.ippoan.nightring.core.PhoneState
import java.time.ZoneId

/**
 * 夜間モードの出入り。
 *
 * 端末本体の着信モード・音量・おやすみモードを書き換えるだけなので、その後アプリが止まっても電話は鳴る。
 *
 * おやすみモードは 2 段構え:
 * - 「電話は全員許可・他は無音」は自分専用の自動ルールで行う。ルールを止めれば利用者の設定に戻る
 * - 利用者や他アプリのおやすみモードが同時に有効だと厳しい方が勝ち、電話が止まる。
 *   そこで夜間だけ端末全体の方針も「電話は全員」にし、終わったら戻す
 */
object NightController {
    private const val CHECK_MS = 15 * 60_000L
    private const val POSTPONE_MS = 60_000L
    private val CONDITION: Uri = Uri.parse("condition://org.ippoan.nightring/night")
    private const val CATEGORIES = Policy.PRIORITY_CATEGORY_CALLS or Policy.PRIORITY_CATEGORY_REPEAT_CALLERS or
        Policy.PRIORITY_CATEGORY_ALARMS or Policy.PRIORITY_CATEGORY_MEDIA

    fun isOn(ctx: Context): Boolean {
        val s = Store(ctx)
        return s.schedule.isOn(System.currentTimeMillis(), ZoneId.systemDefault(), s.manual)
    }

    fun setManual(ctx: Context, on: Boolean) {
        Store(ctx).manual = ManualSwitch(on, System.currentTimeMillis())
        sync(ctx)
    }

    /** あるべき状態に合わせる。何度呼んでもよい。 */
    fun sync(ctx: Context, reapplyVolume: Boolean = false) {
        val store = Store(ctx)
        val now = System.currentTimeMillis()
        Notifications.ensureChannels(ctx)
        if (isOn(ctx)) {
            val entering = !store.nightApplied
            applyRinging(ctx, store, entering || reapplyVolume)
            store.nightApplied = true
            report(ctx, store, entering)
            NightService.start(ctx)
            schedule(ctx, store, now, now + CHECK_MS)
        } else {
            if (store.nightApplied) {
                if (CallHandler.currentState(ctx) == PhoneState.RINGING) {
                    // 鳴っている最中にバイブへ戻すと着信音が消える
                    Timers.set(ctx, Timer.NIGHT, now + POSTPONE_MS)
                    return
                }
                restore(ctx, store)
                store.nightApplied = false
                store.lastWarning = ""
                Notifications.cancelNight(ctx)
                Log.i(TAG, "night off")
            }
            NightService.stop()
            schedule(ctx, store, now, null)
        }
        NightTileService.refresh(ctx)
    }

    private fun schedule(ctx: Context, store: Store, now: Long, check: Long?) {
        val next = listOfNotNull(store.schedule.nextBoundary(now, ZoneId.systemDefault()), check).minOrNull()
        if (next == null) Timers.cancel(ctx, Timer.NIGHT) else Timers.set(ctx, Timer.NIGHT, next)
    }

    private fun report(ctx: Context, store: Store, entering: Boolean) {
        val problems = (Health.ringProblems(ctx) + Health.items(ctx).filter { it.required && !it.ok }.map { it.title })
        val text = problems.joinToString("\n") { "・$it" }
        if (entering) Log.i(TAG, "night on, problems=$problems")
        if (text.isNotEmpty()) {
            if (entering || text != store.lastWarning) Notifications.nightWarning(ctx, text)
        } else if (entering || store.lastWarning.isNotEmpty()) {
            Notifications.nightStarted(ctx)
        }
        store.lastWarning = text
    }

    private fun applyRinging(ctx: Context, store: Store, setVolume: Boolean) {
        guard("dnd") { applyDnd(ctx, store) }
        guard("ringer") {
            val am = ctx.getSystemService(AudioManager::class.java)
            val muted = am.ringerMode != AudioManager.RINGER_MODE_NORMAL
            if (store.savedRinger == null) store.savedRinger = am.ringerMode
            if (muted) am.ringerMode = AudioManager.RINGER_MODE_NORMAL
            // バイブ中は音量が 0 に見えるので、解除した後に読む
            val volume = am.getStreamVolume(AudioManager.STREAM_RING)
            if (store.savedRingVolume == null) store.savedRingVolume = volume
            if (setVolume || muted || volume == 0) {
                am.setStreamVolume(AudioManager.STREAM_RING, nightVolume(am, store), 0)
            }
        }
    }

    private fun nightVolume(am: AudioManager, store: Store): Int {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_RING)
        return (max * store.ringPercent / 100).coerceIn(1, max)
    }

    private fun applyDnd(ctx: Context, store: Store) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) return
        val filter = nm.currentInterruptionFilter
        val policy = nm.notificationPolicy
        if (store.savedPolicy == null) {
            store.savedFilter = filter
            store.savedPolicy = policy
        }
        // 「すべて無音」「アラームのみ」では電話が鳴らない
        if (blocksCalls(filter)) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        if (!allowsAllCalls(policy)) {
            nm.notificationPolicy =
                if (Build.VERSION.SDK_INT >= 30) Policy(
                    policy.priorityCategories or CATEGORIES, Policy.PRIORITY_SENDERS_ANY, policy.priorityMessageSenders,
                    policy.suppressedVisualEffects, policy.priorityConversationSenders,
                ) else Policy(
                    policy.priorityCategories or CATEGORIES, Policy.PRIORITY_SENDERS_ANY, policy.priorityMessageSenders,
                    policy.suppressedVisualEffects,
                )
        }
        setRule(ctx, nm, store, true)
    }

    private fun setRule(ctx: Context, nm: NotificationManager, store: Store, on: Boolean) {
        var id = store.zenRuleId?.takeIf { nm.getAutomaticZenRule(it) != null }
        if (id == null) {
            if (!on) return
            val zen = ZenPolicy.Builder()
                .disallowAllSounds()
                .allowAlarms(true)
                .allowCalls(ZenPolicy.PEOPLE_TYPE_ANYONE)
                .allowRepeatCallers(true)
                .allowMedia(true)
                .build()
            id = nm.addAutomaticZenRule(
                AutomaticZenRule(
                    ctx.getString(R.string.app_name), null, ComponentName(ctx, MainActivity::class.java), CONDITION,
                    zen, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true,
                ),
            )
            store.zenRuleId = id
        }
        nm.setAutomaticZenRuleState(
            id, Condition(CONDITION, if (on) "夜間" else "", if (on) Condition.STATE_TRUE else Condition.STATE_FALSE),
        )
    }

    private fun restore(ctx: Context, store: Store) {
        guard("restore dnd") {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.isNotificationPolicyAccessGranted) {
                setRule(ctx, nm, store, false)
                store.savedPolicy?.let { nm.notificationPolicy = it }
                store.savedFilter?.takeIf { blocksCalls(it) }?.let { nm.setInterruptionFilter(it) }
            }
        }
        guard("restore ringer") {
            val am = ctx.getSystemService(AudioManager::class.java)
            store.savedRingVolume?.let {
                am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                am.setStreamVolume(AudioManager.STREAM_RING, it, 0)
            }
            am.ringerMode = when (store.restoreMode) {
                RestoreMode.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
                RestoreMode.NORMAL -> AudioManager.RINGER_MODE_NORMAL
                RestoreMode.PREVIOUS -> store.savedRinger ?: AudioManager.RINGER_MODE_VIBRATE
            }
        }
        store.savedPolicy = null
        store.savedFilter = null
        store.savedRingVolume = null
        store.savedRinger = null
    }

    fun blocksCalls(filter: Int) =
        filter == NotificationManager.INTERRUPTION_FILTER_NONE || filter == NotificationManager.INTERRUPTION_FILTER_ALARMS

    fun allowsAllCalls(p: Policy) =
        p.priorityCategories and Policy.PRIORITY_CATEGORY_CALLS != 0 && p.priorityCallSenders == Policy.PRIORITY_SENDERS_ANY &&
            p.priorityCategories and Policy.PRIORITY_CATEGORY_ALARMS != 0

    /** 1 つの設定が失敗しても残りは続ける。失敗は Health.ringProblems が実際の状態を見て警告にする。 */
    private inline fun guard(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            Log.e(TAG, "$what failed", e)
        }
    }
}
