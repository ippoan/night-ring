package org.ippoan.nightring.core

import org.json.JSONObject

/**
 * 自己更新の純粋関数。ippoan/chip-remote の Update.kt を元にしている。
 * 配布は GitHub Pages (Release の asset は署名付き URL へのリダイレクトで Android の DL が止まることがある)。
 */
const val VERSION_URL = "https://ippoan.github.io/night-ring/version.json"

data class UpdateInfo(val versionCode: Int, val versionName: String, val apk: String, val sha256: String)

private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

/** 壊れている / 項目が欠けている / https でないなら null (更新しない)。 */
fun parseUpdateInfo(json: String): UpdateInfo? = try {
    val o = JSONObject(json)
    val info = UpdateInfo(
        o.optInt("versionCode", 0),
        o.optString("versionName", ""),
        o.optString("apk", "").trim(),
        o.optString("sha256", "").trim().lowercase(),
    )
    info.takeIf { it.versionCode > 0 && it.apk.startsWith("https://") && SHA256_HEX.matches(it.sha256) }
} catch (e: org.json.JSONException) {
    null
}

/** 版ごとに URL を変え、Pages の CDN キャッシュ (10 分) の古い APK を避ける。 */
fun apkDownloadUrl(info: UpdateInfo): String = "${info.apk}?v=${info.versionCode}"

fun versionCheckUrl(nowMs: Long): String = "$VERSION_URL?t=${nowMs / 60_000}"

fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

const val UPDATE_MARGIN_MS = 30 * 60_000L

/** 更新するとアプリが一度終了するので、夜間・警報中・通話中と、夜間の直前は入れない。 */
fun canInstallNow(night: Boolean, alarmActive: Boolean, inCall: Boolean, nowMs: Long, nextNightMs: Long?): Boolean =
    !night && !alarmActive && !inCall && (nextNightMs == null || nextNightMs - nowMs > UPDATE_MARGIN_MS)
