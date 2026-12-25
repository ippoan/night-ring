package org.ippoan.nightring.core

import java.time.ZoneId

/** WifiInfo の SSID は引用符つき。読めないときは "<unknown ssid>" が返る。 */
fun cleanSsid(raw: String?): String? {
    if (raw == null || raw == "<unknown ssid>") return null
    return raw.removeSurrounding("\"").takeIf { it.isNotEmpty() }
}

/**
 * ワイヤレスデバッグを自動で入れるか。
 * 覚えた Wi-Fi につながっていることが必須で、時間帯があればその間だけ。知らない Wi-Fi では時間帯の中でも入れない。
 */
fun wantWireless(ssid: String?, known: Set<String>, window: NightSchedule?, nowMs: Long, zone: ZoneId): Boolean =
    ssid != null && ssid in known && (window == null || window.isOn(nowMs, zone, null))

enum class WirelessAction { NONE, TURN_ON, TURN_OFF }

/**
 * 接続や時間帯が変わったときだけ動く。変わらない間は手動の切り替えを優先し、上書きしない。
 *
 * @param lastKey 前に判断したときの「接続の番号 + 入れるか」
 * @param byUs 今 ON なのは、自動で入れる条件の中で入れたからか。条件の外で手動で入れたものは自動では切らない
 */
fun decideWireless(connection: Long, want: Boolean, lastKey: String?, byUs: Boolean): Pair<String, WirelessAction> {
    val key = "$connection/$want"
    val action = when {
        key == lastKey -> WirelessAction.NONE
        want -> WirelessAction.TURN_ON
        byUs -> WirelessAction.TURN_OFF
        else -> WirelessAction.NONE
    }
    return key to action
}

/** 最後の判断が「入れる」だったか。 */
fun wantedByKey(key: String?): Boolean = key?.endsWith("/true") == true
