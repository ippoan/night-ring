package org.ippoan.nightdial

import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 「発信係」への頼み方。1 回の接続で 1 件だけ頼む。
 *
 *   発信係 → 頼む側: 使い捨ての値 16 バイト
 *   頼む側 → 発信係: 長さ 2 バイト + AES-256-GCM (頼み)
 *   発信係 → 頼む側: 長さ 2 バイト + AES-256-GCM (答え)
 *
 * 鍵は、発信係の画面に出る登録コード (約 78 ビットの乱数) から作る。コードを知らない相手は頼めず、番号も読めない。
 * 使い捨ての値を暗号に含めるので、盗み聞きした通信をもう一度送っても発信されない。
 */
object Dial {
    const val PORT = 47831
    private const val NONCE = 16
    private const val IV = 12
    private const val MAX = 4096
    private const val REQUEST = "req"
    private const val REPLY = "rep"
    private val random = SecureRandom()

    data class Reply(val ok: Boolean, val name: String, val error: String)

    /** 頼みを読み、答えを返す。コードの違う相手には何も答えない (false)。 */
    fun serve(input: InputStream, output: OutputStream, code: String, handle: (JSONObject) -> Reply): Boolean {
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        output.write(nonce)
        output.flush()
        val request = read(input, code, REQUEST, nonce) ?: return false
        val r = handle(request)
        write(output, code, REPLY, nonce, JSONObject().put("ok", r.ok).put("name", r.name).put("error", r.error))
        return true
    }

    /** @return 答え。相手が発信係でない、またはコードが違えば null */
    fun ask(input: InputStream, output: OutputStream, code: String, request: JSONObject): Reply? {
        val nonce = ByteArray(NONCE)
        try {
            DataInputStream(input).readFully(nonce)
            write(output, code, REQUEST, nonce, request)
            val r = read(input, code, REPLY, nonce) ?: return null
            return Reply(r.optBoolean("ok"), r.optString("name"), r.optString("error"))
        } catch (e: java.io.EOFException) {
            return null
        }
    }

    fun hello(): JSONObject = JSONObject().put("op", "hello")
    fun dial(number: String): JSONObject = JSONObject().put("op", "dial").put("number", number)

    private fun write(output: OutputStream, code: String, way: String, nonce: ByteArray, body: JSONObject) {
        val iv = ByteArray(IV).also(random::nextBytes)
        val sealed = cipher(Cipher.ENCRYPT_MODE, code, iv, way, nonce).doFinal(body.toString().toByteArray())
        val out = DataOutputStream(output)
        out.writeShort(IV + sealed.size)
        out.write(iv + sealed)
        out.flush()
    }

    /** 開けなければ null。 */
    private fun read(input: InputStream, code: String, way: String, nonce: ByteArray): JSONObject? {
        val data = DataInputStream(input)
        val size = data.readUnsignedShort()
        if (size <= IV || size > MAX) return null
        val frame = ByteArray(size).also(data::readFully)
        return try {
            val iv = frame.copyOf(IV)
            JSONObject(String(cipher(Cipher.DECRYPT_MODE, code, iv, way, nonce).doFinal(frame, IV, size - IV)))
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: JSONException) {
            null
        }
    }

    private fun cipher(mode: Int, code: String, iv: ByteArray, way: String, nonce: ByteArray): Cipher {
        val key = MessageDigest.getInstance("SHA-256").digest(("nightdial1:" + normalizeCode(code)).toByteArray())
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD(way.toByteArray() + nonce)
        }
    }

    // --- 登録コード ---

    /** 読み間違えやすい 0/O, 1/I/L, U を除いた 30 文字。16 文字で約 78 ビット。 */
    private const val LETTERS = "23456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val CODE_LENGTH = 16

    fun newCode(): String = (1..CODE_LENGTH).map { LETTERS[random.nextInt(LETTERS.length)] }.joinToString("")

    fun showCode(code: String): String = code.chunked(4).joinToString("-")

    fun normalizeCode(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }

    fun validCode(code: String): Boolean = normalizeCode(code).let { c -> c.length == CODE_LENGTH && c.all { it in LETTERS } }

    private const val QR = "NIGHTDIAL:"

    /** 発信係の画面に出す QR の中身。英大文字と数字だけなので、粗い QR で済む */
    fun qrText(code: String): String = QR + normalizeCode(code)

    /** 読んだ QR の登録コード。発信係の QR でなければ null */
    fun codeFromQr(text: String?): String? = text?.takeIf { it.startsWith(QR) }?.removePrefix(QR)?.takeIf(::validCode)

    /** * と # は転送設定などの操作になるので通さない。 */
    fun dialable(number: String?): Boolean = number != null && Regex("\\+?[0-9]{3,20}").matches(number)
}

/** 番号の見た目の区切りを取る。発信できない形なら null。 */
fun cleanNumber(raw: String?): String? = raw?.filterNot { it in " -()" }?.takeIf(Dial::dialable)
