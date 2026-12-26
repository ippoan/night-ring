package org.ippoan.nightring

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import org.ippoan.nightring.core.CallRecord
import org.ippoan.nightring.core.ManualSwitch
import org.ippoan.nightring.core.NightSchedule
import org.ippoan.nightring.core.PhoneState

/** 夜間モードを切ったときの着信モード。 */
enum class RestoreMode(val label: String) { VIBRATE("バイブ"), NORMAL("音を鳴らす"), PREVIOUS("元の状態") }

/**
 * 設定と状態の保存先。再起動後のロック解除前でも読めるよう、端末保護ストレージに置く。
 * 直後にプロセスが落ちても残るよう、書き込みはすべて commit。
 */
class Store(context: Context) {
    private val p: SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences("night-ring", Context.MODE_PRIVATE)

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        p.edit().apply(block).commit()
    }

    // --- 設定 ---
    var schedule: NightSchedule
        get() = NightSchedule(p.getBoolean("auto", true), p.getInt("start", 22 * 60), p.getInt("end", 6 * 60))
        set(v) = edit { putBoolean("auto", v.auto); putInt("start", v.startMinute); putInt("end", v.endMinute) }
    var ringPercent: Int
        get() = p.getInt("ringPercent", 100)
        set(v) = edit { putInt("ringPercent", v) }
    var restoreMode: RestoreMode
        get() = RestoreMode.entries.find { it.name == p.getString("restoreMode", null) } ?: RestoreMode.PREVIOUS
        set(v) = edit { putString("restoreMode", v.name) }
    var continuousMinutes: Int
        get() = p.getInt("continuousMinutes", 15)
        set(v) = edit { putInt("continuousMinutes", v) }
    var autoUpdate: Boolean
        get() = p.getBoolean("autoUpdate", true)
        set(v) = edit { putBoolean("autoUpdate", v) }

    // --- 夜間モード ---
    var manual: ManualSwitch?
        get() = if (p.contains("manualAt")) ManualSwitch(p.getBoolean("manualOn", false), p.getLong("manualAt", 0)) else null
        set(v) = edit {
            if (v == null) { remove("manualOn"); remove("manualAt") }
            else { putBoolean("manualOn", v.on); putLong("manualAt", v.atMs) }
        }
    var nightApplied: Boolean
        get() = p.getBoolean("nightApplied", false)
        set(v) = edit { putBoolean("nightApplied", v) }
    var lastWarning: String
        get() = p.getString("lastWarning", "")!!
        set(v) = edit { putString("lastWarning", v) }
    var zenRuleId: String?
        get() = p.getString("zenRuleId", null)
        set(v) = edit { putString("zenRuleId", v) }

    /** 夜間モードに入る前の状態。null なら未保存。 */
    var savedRinger: Int?
        get() = intOrNull("savedRinger")
        set(v) = putOrRemove("savedRinger", v)
    var savedRingVolume: Int?
        get() = intOrNull("savedRingVolume")
        set(v) = putOrRemove("savedRingVolume", v)
    var savedFilter: Int?
        get() = intOrNull("savedFilter")
        set(v) = putOrRemove("savedFilter", v)
    var savedPolicy: NotificationManager.Policy?
        get() {
            val v = p.getString("savedPolicy", null)?.split(",")?.map { it.toInt() } ?: return null
            return if (Build.VERSION.SDK_INT >= 30) NotificationManager.Policy(v[0], v[1], v[2], v[3], v[4])
            else NotificationManager.Policy(v[0], v[1], v[2], v[3])
        }
        set(v) = edit {
            if (v == null) remove("savedPolicy")
            else putString(
                "savedPolicy",
                listOf(
                    v.priorityCategories, v.priorityCallSenders, v.priorityMessageSenders, v.suppressedVisualEffects,
                    if (Build.VERSION.SDK_INT >= 30) v.priorityConversationSenders else 0,
                ).joinToString(","),
            )
        }

    // --- 着信 ---
    var call: CallRecord
        get() = CallRecord(
            PhoneState.entries.find { it.name == p.getString("callState", null) } ?: PhoneState.IDLE,
            p.getString("callNumber", null),
            p.getBoolean("callWatch", false),
        )
        set(v) = edit {
            putString("callState", v.state.name); putString("callNumber", v.number); putBoolean("callWatch", v.watch)
        }

    // --- 警報 ---
    val alarmStartedAt: Long get() = p.getLong("alarmStartedAt", 0)
    val alarmActive: Boolean get() = alarmStartedAt != 0L
    val alarmNumber: String? get() = p.getString("alarmNumber", null)
    val alarmTest: Boolean get() = p.getBoolean("alarmTest", false)
    /** 警報中に再着信したので引っ込めている */
    var alarmSuspended: Boolean
        get() = p.getBoolean("alarmSuspended", false)
        set(v) = edit { putBoolean("alarmSuspended", v) }
    var savedAlarmVolume: Int?
        get() = intOrNull("savedAlarmVolume")
        set(v) = putOrRemove("savedAlarmVolume", v)

    fun setAlarm(startedAtMs: Long, number: String?, test: Boolean) = edit {
        putLong("alarmStartedAt", startedAtMs); putString("alarmNumber", number)
        putBoolean("alarmTest", test); putBoolean("alarmSuspended", false)
    }

    fun clearAlarm() = edit {
        remove("alarmStartedAt"); remove("alarmNumber"); remove("alarmTest"); remove("alarmSuspended")
    }

    // --- ワイヤレスデバッグ ---
    var wirelessAuto: Boolean
        get() = p.getBoolean("wirelessAuto", false)
        set(v) = edit { putBoolean("wirelessAuto", v) }
    var wirelessNetworks: Set<String>
        get() = p.getStringSet("wirelessNetworks", emptySet())!!.toSet()
        set(v) = edit { putStringSet("wirelessNetworks", v) }
    /** 時間帯。auto が false なら時間を問わない */
    var wirelessWindow: NightSchedule
        get() = NightSchedule(p.getBoolean("wirelessTimed", false), p.getInt("wirelessStart", 8 * 60), p.getInt("wirelessEnd", 20 * 60))
        set(v) = edit {
            putBoolean("wirelessTimed", v.auto); putInt("wirelessStart", v.startMinute); putInt("wirelessEnd", v.endMinute)
        }
    var wirelessConnection: Long
        get() = p.getLong("wirelessConnection", 0)
        set(v) = edit { putLong("wirelessConnection", v) }
    var wirelessKey: String?
        get() = p.getString("wirelessKey", null)
        set(v) = edit { putString("wirelessKey", v) }
    /** この携帯で、自分の待ち受けを見つけられたことがある */
    var wirelessSeen: Boolean
        get() = p.getBoolean("wirelessSeen", false)
        set(v) = edit { putBoolean("wirelessSeen", v) }
    var wirelessByUs: Boolean
        get() = p.getBoolean("wirelessByUs", false)
        set(v) = edit { putBoolean("wirelessByUs", v) }

    // --- 発信係 ---
    val dialerCode: String? get() = p.getString("dialerCode", null)
    /** 前に見つけた場所。変わっていれば探し直す */
    val dialerAddress: String? get() = p.getString("dialerAddress", null)
    val dialerName: String get() = p.getString("dialerName", "")!!

    fun setDialer(code: String?, address: String?, name: String) = edit {
        putString("dialerCode", code); putString("dialerAddress", address); putString("dialerName", name)
    }

    // --- 更新 ---
    var updateStatus: String
        get() = p.getString("updateStatus", "")!!
        set(v) = edit { putString("updateStatus", v) }

    private fun intOrNull(key: String): Int? = if (p.contains(key)) p.getInt(key, 0) else null
    private fun putOrRemove(key: String, v: Int?) = edit { if (v == null) remove(key) else putInt(key, v) }
}
