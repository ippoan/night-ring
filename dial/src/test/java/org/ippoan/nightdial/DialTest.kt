package org.ippoan.nightdial

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class DialTest {
    private val code = Dial.newCode()

    /** 発信係を 1 回だけ立て、頼んだ結果と、発信係に届いた中身を返す。 */
    private fun talk(serverCode: String, clientCode: String, request: org.json.JSONObject): Pair<Dial.Reply?, String?> {
        var got: String? = null
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val t = thread {
                server.accept().use { s ->
                    Dial.serve(s.getInputStream(), s.getOutputStream(), serverCode) { got = it.toString(); Dial.Reply(true, "SHV43", "") }
                }
            }
            val reply = Socket(server.inetAddress, server.localPort).use { s ->
                s.soTimeout = 3000
                try { Dial.ask(s.getInputStream(), s.getOutputStream(), clientCode, request) } catch (e: IOException) { null }
            }
            t.join()
            return reply to got
        }
    }

    @Test fun 頼みが届き答えが返る() {
        val (reply, got) = talk(code, Dial.showCode(code).lowercase(), Dial.dial("0312345678"))
        assertEquals(Dial.Reply(true, "SHV43", ""), reply)
        assertEquals("0312345678", org.json.JSONObject(got!!).getString("number"))
    }

    @Test fun コードが違えば頼めない() {
        val (reply, got) = talk(code, Dial.newCode(), Dial.dial("0312345678"))
        assertNull(reply)
        assertNull("中身は渡らない", got)
    }

    @Test fun 盗み聞きした頼みをもう一度送っても通らない() {
        // 1 回目の通信を記録する
        val sent = ByteArrayOutputStream()
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val t = thread { server.accept().use { s -> Dial.serve(s.getInputStream(), s.getOutputStream(), code) { Dial.Reply(true, "", "") } } }
            Socket(server.inetAddress, server.localPort).use { s ->
                val tee = object : java.io.OutputStream() {
                    override fun write(b: Int) { sent.write(b); s.getOutputStream().write(b) }
                }
                assertTrue(Dial.ask(s.getInputStream(), tee, code, Dial.dial("0312345678"))!!.ok)
            }
            t.join()
        }
        var called = false
        val accepted = Dial.serve(ByteArrayInputStream(sent.toByteArray()), ByteArrayOutputStream(), code) { called = true; Dial.Reply(true, "", "") }
        assertFalse(accepted)
        assertFalse(called)
    }

    @Test fun こわれた通信で落ちない() {
        for (bytes in listOf(byteArrayOf(0, 5, 1, 2, 3, 4, 5), ByteArray(40) { -1 })) {
            assertFalse(Dial.serve(ByteArrayInputStream(bytes), ByteArrayOutputStream(), code) { fail(); Dial.Reply(true, "", "") })
        }
    }

    @Test fun QRで登録コードを渡す() {
        assertEquals(code, Dial.codeFromQr(Dial.qrText(code)))
        for (bad in listOf(null, "", code, "https://example.com/", "NIGHTDIAL:ABCD")) assertNull(bad, Dial.codeFromQr(bad))
    }

    @Test fun 登録コード() {
        assertTrue(Dial.validCode(code))
        assertTrue(Dial.validCode(Dial.showCode(code)))
        assertEquals(19, Dial.showCode(code).length)
        assertNotEquals(code, Dial.newCode())
        for (bad in listOf("", "ABCD", code.dropLast(1), code.dropLast(1) + "0")) assertFalse(bad, Dial.validCode(bad))
    }

    @Test fun 発信できる番号() {
        assertEquals("0312345678", cleanNumber("03-1234-5678"))
        assertEquals("+81312345678", cleanNumber("+81 (3) 1234-5678"))
        for (bad in listOf(null, "", "12", "*21*0312345678#", "+", "abc", "0312345678;1")) assertNull(bad, cleanNumber(bad))
    }
}
