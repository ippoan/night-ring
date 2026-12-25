package org.ippoan.nightring.core

import org.ippoan.nightdial.cleanNumber
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** @param type CallLog.Calls.TYPE の値 */
data class LoggedCall(val number: String?, val name: String?, val type: Int, val atMs: Long)

/** @param number 発信できる形の番号。非通知や * # を含むものは null */
data class CallRow(val number: String?, val name: String?, val shown: String?, val type: Int, val atMs: Long, val count: Int)

/** 新しい順の履歴を、続けて同じ番号・同じ種類のものは 1 行にまとめる。 */
fun callRows(calls: List<LoggedCall>): List<CallRow> {
    val rows = mutableListOf<CallRow>()
    for (c in calls) {
        // 昔の端末は非通知を -1 などの負の数で記録する
        val shown = c.number?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("-") }
        val last = rows.lastOrNull()
        if (last != null && shown != null && last.shown == shown && last.type == c.type) {
            rows[rows.lastIndex] = last.copy(count = last.count + 1)
        } else {
            rows += CallRow(cleanNumber(shown), c.name?.takeIf { it.isNotBlank() }, shown, c.type, c.atMs, 1)
        }
    }
    return rows
}

fun callKind(type: Int): String = when (type) {
    1 -> "応答"
    3 -> "不在"
    4 -> "留守番電話"
    5 -> "拒否"
    6 -> "ブロック"
    7 -> "他の端末で応答"
    else -> "着信"
}

fun callTime(atMs: Long, nowMs: Long, zone: ZoneId): String {
    val at = Instant.ofEpochMilli(atMs).atZone(zone)
    val time = "%d:%02d".format(at.hour, at.minute)
    val today: LocalDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    return when (ChronoUnit.DAYS.between(at.toLocalDate(), today)) {
        0L -> "今日 $time"
        1L -> "昨日 $time"
        else -> "${at.monthValue}/${at.dayOfMonth} $time"
    }
}
