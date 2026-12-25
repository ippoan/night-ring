package org.ippoan.nightring.core

import org.junit.Assert.*
import org.junit.Test

class UpdateTest {
    private val sha = "a".repeat(64)
    private fun json(code: Int = 5, apk: String = "https://example.com/a.apk", s: String = sha) =
        """{"versionCode":$code,"versionName":"0.1.5","apk":"$apk","sha256":"$s"}"""

    @Test fun 正しいJSON() =
        assertEquals(UpdateInfo(5, "0.1.5", "https://example.com/a.apk", sha), parseUpdateInfo(json()))

    @Test fun 不正なJSONは更新しない() {
        assertNull(parseUpdateInfo("<html>"))
        assertNull(parseUpdateInfo("{}"))
        assertNull(parseUpdateInfo(json(code = 0)))
        assertNull(parseUpdateInfo(json(apk = "http://example.com/a.apk")))
        assertNull(parseUpdateInfo(json(s = "abc")))
    }

    @Test fun 夜間や警報中や直前は入れない() {
        assertTrue(canInstallNow(false, false, false, 0, null))
        assertTrue(canInstallNow(false, false, false, 0, UPDATE_MARGIN_MS + 1))
        assertFalse(canInstallNow(false, false, false, 0, UPDATE_MARGIN_MS))
        assertFalse(canInstallNow(true, false, false, 0, null))
        assertFalse(canInstallNow(false, true, false, 0, null))
        assertFalse(canInstallNow(false, false, true, 0, null))
    }
}
