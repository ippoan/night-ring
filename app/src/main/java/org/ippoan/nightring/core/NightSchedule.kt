package org.ippoan.nightring.core

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** 手動で切り替えた記録。 */
data class ManualSwitch(val on: Boolean, val atMs: Long)

/**
 * 夜間モードの時刻判定。
 *
 * 「開始時刻」「終了時刻」「手動の切り替え」のうち、いちばん最後に起きたものが今の状態を決める。
 * だから昼に手動 ON すると次の終了時刻まで続き、夜に手動 OFF すると次の開始時刻まで切れたまま。
 *
 * @param startMinute / endMinute 0:00 からの分。同じ値なら自動切替なしとして扱う
 */
data class NightSchedule(val auto: Boolean, val startMinute: Int, val endMinute: Int) {

    private val scheduled get() = auto && startMinute != endMinute

    fun isOn(nowMs: Long, zone: ZoneId, manual: ManualSwitch?): Boolean {
        if (!scheduled) return manual?.on ?: false
        val lastStart = boundary(startMinute, nowMs, zone, past = true)
        val lastEnd = boundary(endMinute, nowMs, zone, past = true)
        // 時計が戻って手動の記録が未来になっても、手動を最新とみなす
        if (manual != null && manual.atMs >= maxOf(lastStart, lastEnd)) return manual.on
        return lastStart > lastEnd
    }

    /** 次の開始または終了の時刻。自動切替なしなら null。 */
    fun nextBoundary(nowMs: Long, zone: ZoneId): Long? {
        if (!scheduled) return null
        return minOf(
            boundary(startMinute, nowMs, zone, past = false),
            boundary(endMinute, nowMs, zone, past = false),
        )
    }

    fun nextStart(nowMs: Long, zone: ZoneId): Long? =
        if (scheduled) boundary(startMinute, nowMs, zone, past = false) else null

    /** past = true なら now 以前で最後、false なら now より後で最初の、その時刻。 */
    private fun boundary(minute: Int, nowMs: Long, zone: ZoneId, past: Boolean): Long {
        val time = LocalTime.of(minute / 60, minute % 60)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val candidates = (-1L..1L).map { today.plusDays(it).atTime(time).atZone(zone).toInstant().toEpochMilli() }
        return if (past) candidates.last { it <= nowMs } else candidates.first { it > nowMs }
    }
}
