package org.ippoan.nightring

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.app.NotificationManager.Policy
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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
    const val SETTLE_MS = 2_000L
    private const val POLICY_TRIES = 10
    private const val POLICY_WAIT_MS = 50L
    private val handler = Handler(Looper.getMainLooper())
    private const val VOLUME_PROBLEM = "着信音量を上げられませんでした"
    private val CONDITION: Uri = Uri.parse("condition://org.ippoan.nightring/night")
    private const val CATEGORIES = Policy.PRIORITY_CATEGORY_CALLS or Policy.PRIORITY_CATEGORY_REPEAT_CALLERS or
        Policy.PRIORITY_CATEGORY_ALARMS or Policy.PRIORITY_CATEGORY_MEDIA

    fun isOn(ctx: Context): Boolean {
        val s = Store(ctx)
        return s.schedule.isOn(System.currentTimeMillis(), ZoneId.systemDefault(), s.manual)
    }

    fun setManual(ctx: Context, on: Boolean, direct: Boolean = false) {
        Store(ctx).manual = ManualSwitch(on, System.currentTimeMillis())
        sync(ctx, direct)
    }

    /**
     * あるべき状態に合わせる。何度呼んでもよい。
     *
     * Android 17 以降、フォアグラウンドサービスが動いていないと音量の変更が黙って無視される。
     * そのため実際の変更 (apply) は NightService を起動し、その中で行う。
     *
     * @param direct アプリの画面が見えているので、その場でも変更する (画面にすぐ結果を出すため)
     */
    fun sync(ctx: Context, direct: Boolean = false, reapplyVolume: Boolean = false) {
        val store = Store(ctx)
        val on = isOn(ctx)
        val now = System.currentTimeMillis()
        schedule(ctx, store, now, if (on) now + CHECK_MS else null)
        if (on || store.nightApplied) {
            val later = NightService.start(ctx)
            // 起動できなくても、変えられるだけ変える。変えられなければ警告が出る
            if (!later || direct) apply(ctx, reapplyVolume)
        }
        NightTileService.refresh(ctx)
    }

    fun apply(ctx: Context, reapplyVolume: Boolean = false) {
        val store = Store(ctx)
        Notifications.ensureChannels(ctx)
        if (isOn(ctx)) {
            val entering = !store.nightApplied
            applyRinging(ctx, store, entering, reapplyVolume)
            store.nightApplied = true
            checkLater(ctx.applicationContext, entering)
            return
        }
        cancelCheck()
        if (store.nightApplied) {
            if (CallHandler.currentState(ctx) == PhoneState.RINGING) {
                // 鳴っている最中にバイブへ戻すと着信音が消える
                Timers.set(ctx, Timer.NIGHT, System.currentTimeMillis() + POSTPONE_MS)
                return
            }
            restore(ctx, store)
            store.nightApplied = false
            store.lastWarning = ""
            Notifications.cancelNight(ctx)
            Log.i(TAG, "night off")
        }
        NightService.stop()
    }

    /** まだ済んでいない点検が、夜間モードの開始時のものか。 */
    private var checkEntering = false

    /**
     * OS への反映に少しかかるので、待ってから実際の値を確かめる。
     * 予約は最新の 1 つだけにする。前の ON の点検が次の ON の途中で動くと、反映前の状態を見て
     * 利用者のおやすみモードを誤って止めてしまう。
     */
    private fun checkLater(app: Context, entering: Boolean) {
        val wasEntering = checkEntering
        cancelCheck()
        checkEntering = entering || wasEntering
        handler.postDelayed({
            val store = Store(app)
            if (!isOn(app) || !store.nightApplied) return@postDelayed cancelCheck()
            // 別のモードを止めたら、その反映も待ってから報告する
            if (stopBlockingModes(app, store)) {
                handler.postDelayed({ finishCheck(app) }, SETTLE_MS)
            } else {
                finishCheck(app)
            }
        }, SETTLE_MS)
    }

    private fun finishCheck(app: Context) {
        val entering = checkEntering
        checkEntering = false
        if (isOn(app)) report(app, Store(app), entering)
    }

    private fun cancelCheck() {
        handler.removeCallbacksAndMessages(null)
        checkEntering = false
    }

    private fun schedule(ctx: Context, store: Store, now: Long, check: Long?) {
        val next = listOfNotNull(store.schedule.nextBoundary(now, ZoneId.systemDefault()), check).minOrNull()
        if (next == null) Timers.cancel(ctx, Timer.NIGHT) else Timers.set(ctx, Timer.NIGHT, next)
    }

    private fun report(ctx: Context, store: Store, entering: Boolean) {
        val am = ctx.getSystemService(AudioManager::class.java)
        // 利用者が後から下げた分は警告しない。上げられなかったときは、直るまで警告を残す
        val quiet = (entering || VOLUME_PROBLEM in store.lastWarning) &&
            am.getStreamVolume(AudioManager.STREAM_RING) < nightVolume(am, store)
        val problems = (Health.ringProblems(ctx) + (if (quiet) listOf(VOLUME_PROBLEM) else emptyList()) +
            Health.items(ctx).filter { it.required && !it.ok }.map { it.title })
        val text = problems.joinToString("\n") { "・$it" }
        if (entering) Log.i(TAG, "night on, problems=$problems")
        if (text.isNotEmpty()) {
            if (entering || text != store.lastWarning) Notifications.nightWarning(ctx, text)
        } else if (entering || store.lastWarning.isNotEmpty()) {
            Notifications.nightStarted(ctx)
        }
        store.lastWarning = text
    }

    private fun applyRinging(ctx: Context, store: Store, entering: Boolean, reapplyVolume: Boolean) {
        val am = ctx.getSystemService(AudioManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (store.savedRinger == null) store.savedRinger = ringerMode(ctx)
        guard("filter") {
            if (nm.isNotificationPolicyAccessGranted) {
                val filter = nm.currentInterruptionFilter
                if (store.savedPolicy == null) {
                    store.savedFilter = filter
                    store.savedPolicy = nm.notificationPolicy
                }
                // 「すべて無音」「アラームのみ」では電話が鳴らない
                if (blocksCalls(filter)) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                allowAllCalls(nm)
            }
        }
        val muted = ringerMode(ctx) != AudioManager.RINGER_MODE_NORMAL
        guard("ringer") {
            if (muted) unmuteRinger(am)
            // バイブ中は音量が 0 に見えるので、解除した後に読む
            val volume = am.getStreamVolume(AudioManager.STREAM_RING)
            if (store.savedRingVolume == null) store.savedRingVolume = volume
            if (entering || reapplyVolume || muted || volume == 0) {
                am.setStreamVolume(AudioManager.STREAM_RING, nightVolume(am, store), 0)
            }
        }
        // バイブを解除すると OS がおやすみモードを切ることがあるので、必ずその後に行う
        guard("dnd") {
            if (nm.isNotificationPolicyAccessGranted) {
                // 切られたルールは、いったん止めないと再び有効にならない
                if (entering || muted) setRule(ctx, nm, store, false)
                setRule(ctx, nm, store, true)
            }
        }
    }

    /**
     * 他のアプリのモード (Digital Wellbeing の「おやすみ時間」など) は自分の方針を持ち、重なると厳しい方が勝つ。
     * 「お気に入りの連絡先だけ」のモードが有効だと他の人の電話が鳴らないので、止めてから自分のルールを入れ直す。
     * 止めたモードは、次にその開始時刻が来れば元どおり始まる。targetSdk 35 以上ではこの方法は使えない。
     */
    private fun stopBlockingModes(ctx: Context, store: Store): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted || Health.dndAllowsAllCalls(ctx)) return false
        Log.w(TAG, "another mode blocks calls; turning it off")
        guard("stop modes") {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            setRule(ctx, nm, store, false)
            setRule(ctx, nm, store, true)
        }
        return true
    }

    /**
     * バイブを解除する。ringerMode への代入は、利用者が入れたおやすみモードまで切ってしまうので、
     * 音量ボタンと同じ経路を使う。効かない端末でだけ代入に頼る (鳴ることを優先)。
     */
    private fun unmuteRinger(am: AudioManager) {
        am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_ALLOW_RINGER_MODES)
        if (am.getStreamVolume(AudioManager.STREAM_RING) == 0) am.ringerMode = AudioManager.RINGER_MODE_NORMAL
    }

    /**
     * 利用者が手動で入れたおやすみモードが有効か。時刻などで動くモードは自分の方針を持つので、合わせた結果が
     * 端末全体の方針とずれる。それを手動とみなして入れ直すと、時刻が過ぎても切れなくなる。
     */
    private fun isManualDndOn(ctx: Context, nm: NotificationManager): Boolean {
        // 自分のルールを止めた直後は、NotificationManager の返す値がまだ古い。OS が計算し直すのを少しだけ待つ
        repeat(POLICY_TRIES) {
            Thread.sleep(POLICY_WAIT_MS)
            if (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_PRIORITY || zenSetting(ctx) == 0) return false
            if (Build.VERSION.SDK_INT < 30) return true
            val all = nm.consolidatedNotificationPolicy
            val global = nm.notificationPolicy
            if (all.priorityCategories == global.priorityCategories && all.priorityCallSenders == global.priorityCallSenders) return true
        }
        return false
    }

    /** おやすみモードの設定値 (0 = なし)。currentInterruptionFilter と違い、変更と同時に変わる。読めなければ null。 */
    private fun zenSetting(ctx: Context): Int? = try {
        Settings.Global.getInt(ctx.contentResolver, "zen_mode")
    } catch (e: Settings.SettingNotFoundException) {
        null
    } catch (e: SecurityException) {
        null
    }

    private fun nightVolume(am: AudioManager, store: Store): Int {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_RING)
        return (max * store.ringPercent / 100).coerceIn(1, max)
    }

    private fun allowAllCalls(nm: NotificationManager) {
        val policy = nm.notificationPolicy
        if (allowsAllCalls(policy)) return
        nm.notificationPolicy =
            if (Build.VERSION.SDK_INT >= 30) Policy(
                policy.priorityCategories or CATEGORIES, Policy.PRIORITY_SENDERS_ANY, policy.priorityMessageSenders,
                policy.suppressedVisualEffects, policy.priorityConversationSenders,
            ) else Policy(
                policy.priorityCategories or CATEGORIES, Policy.PRIORITY_SENDERS_ANY, policy.priorityMessageSenders,
                policy.suppressedVisualEffects,
            )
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
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val access = nm.isNotificationPolicyAccessGranted
        var manualDnd = false
        guard("restore dnd") {
            if (access) {
                setRule(ctx, nm, store, false)
                store.savedPolicy?.let { nm.notificationPolicy = it }
                manualDnd = isManualDndOn(ctx, nm)
            }
        }
        guard("restore ringer") {
            val am = ctx.getSystemService(AudioManager::class.java)
            store.savedRingVolume?.takeIf { it > 0 }?.let { am.setStreamVolume(AudioManager.STREAM_RING, it, 0) }
            val mode = when (store.restoreMode) {
                RestoreMode.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
                RestoreMode.NORMAL -> AudioManager.RINGER_MODE_NORMAL
                RestoreMode.PREVIOUS -> store.savedRinger ?: AudioManager.RINGER_MODE_VIBRATE
            }
            if (mode != AudioManager.RINGER_MODE_NORMAL) am.ringerMode = mode
            else if (am.getStreamVolume(AudioManager.STREAM_RING) == 0) unmuteRinger(am)
        }
        guard("restore filter") {
            val saved = store.savedFilter
            if (!access) return@guard
            if (saved != null && blocksCalls(saved)) nm.setInterruptionFilter(saved)
            // ringerMode への代入は、利用者が入れたおやすみモードまで切る
            else if (manualDnd) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        }
        store.savedPolicy = null
        store.savedFilter = null
        store.savedRingVolume = null
        store.savedRinger = null
    }

    /**
     * 実際の着信モード。おやすみモード中の AudioManager.getRingerMode() は、音が鳴る状態でも「無音」と返す。
     */
    fun ringerMode(ctx: Context): Int = Settings.Global.getInt(
        ctx.contentResolver, Settings.Global.MODE_RINGER, ctx.getSystemService(AudioManager::class.java).ringerMode,
    )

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
