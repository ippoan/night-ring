package org.ippoan.nightdialer

import android.content.Context
import org.ippoan.nightdial.Dial

class Settings(context: Context) {
    private val p = context.getSharedPreferences("dialer", Context.MODE_PRIVATE)

    /** 登録コード。初めて読むときに作る */
    val code: String
        get() = synchronized(Settings::class.java) { p.getString("code", null) ?: renew() }

    fun renew(): String = Dial.newCode().also { p.edit().putString("code", it).commit() }
}
