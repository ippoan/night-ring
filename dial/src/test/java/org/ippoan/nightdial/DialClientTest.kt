package org.ippoan.nightdial

import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class DialClientTest {
    private val code = Dial.newCode()
    private val own = InetAddress.getByName("127.0.9.1") as Inet4Address
    private val got = CopyOnWriteArrayList<String>()

    /** 127.0.9.7 で発信係を動かす。answer が false なら、頼みを受けた後に黙って切る。 */
    private fun <T> serving(answer: Boolean = true, block: (Int) -> T): T =
        ServerSocket(0, 50, InetAddress.getByName("127.0.9.7")).use { server ->
            thread(isDaemon = true) {
                while (true) {
                    val s = try { server.accept() } catch (e: java.io.IOException) { break }
                    try {
                        s.use {
                            Dial.serve(it.getInputStream(), it.getOutputStream(), code) { r ->
                                got += r.getString("op")
                                if (!answer && r.getString("op") == "dial") it.close()
                                Dial.Reply(true, "SHV43", "")
                            }
                        }
                    } catch (e: java.io.IOException) {
                        // 相手が切った
                    }
                }
            }
            block(server.localPort)
        }

    @Test fun 同じ範囲から探して頼む() = serving { port ->
        val client = DialClient(code, port)
        val found = client.find(null, own)
        assertEquals("127.0.9.7", found?.address)
        assertEquals("SHV43", found?.reply?.name)
        assertTrue(client.dial(found!!.address, "0312345678").ok)
        assertEquals(listOf("hello", "dial"), got)
    }

    @Test fun 前の場所にいなければ探し直す() = serving { port ->
        assertEquals("127.0.9.7", DialClient(code, port).find("127.0.9.8", own)?.address)
        got.clear()
        assertEquals("127.0.9.7", DialClient(code, port).find("127.0.9.7", own)?.address)
        assertEquals("前の場所にいれば 1 回で済む", listOf("hello"), got)
    }

    @Test fun コードが違えば見つからない() = serving { port ->
        assertNull(DialClient(Dial.newCode(), port).find("127.0.9.7", own))
        assertTrue(got.isEmpty())
    }

    @Test fun 答えが無くても頼み直さない() = serving(answer = false) { port ->
        val reply = DialClient(code, port).dial("127.0.9.7", "0312345678")
        assertFalse(reply.ok)
        assertTrue(reply.error, reply.error.contains("分かりません"))
        assertEquals(listOf("dial"), got)
    }

    @Test fun つながらなければ発信していないと分かる() {
        val port = serving { it }
        assertTrue(DialClient(code, port).dial("127.0.9.7", "0312345678").error.contains("発信していません"))
    }
}
