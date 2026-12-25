package org.ippoan.nightdial

import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors

/**
 * 発信係を LAN の中から探して頼む側。
 * @param bind つなぐ前のソケットを Wi-Fi に結ぶ
 */
class DialClient(private val code: String, private val port: Int = Dial.PORT, private val bind: (Socket) -> Unit = {}) {
    data class Found(val address: String, val reply: Dial.Reply)

    /** 前回の場所、だめなら [own] と同じ /24 を探す。コードの合う相手がいなければ null */
    fun find(last: String?, own: Inet4Address): Found? {
        last?.let { hello(it)?.let { found -> return found } }
        val pool = Executors.newFixedThreadPool(THREADS) { Thread(it).apply { isDaemon = true } }
        try {
            val prefix = own.hostAddress!!.substringBeforeLast('.')
            val all = ExecutorCompletionService<Found?>(pool)
            val hosts = (1..254).map { "$prefix.$it" }
            hosts.forEach { all.submit { hello(it) } }
            repeat(hosts.size) { all.take().get()?.let { found -> return found } }
            return null
        } finally {
            pool.shutdownNow()
        }
    }

    private fun hello(address: String): Found? = try {
        open(address).use { ask(it, Dial.hello(), HELLO_MS) }?.let { Found(address, it) }
    } catch (e: IOException) {
        null
    }

    /** 1 回だけ頼む。送った後に答えが無いときも、二重に掛けないようやり直さない。 */
    fun dial(address: String, number: String): Dial.Reply {
        val socket = try {
            open(address)
        } catch (e: IOException) {
            return Dial.Reply(false, "", "発信係につながりませんでした。発信していません")
        }
        return try {
            socket.use { ask(it, Dial.dial(number), DIAL_MS) }
        } catch (e: IOException) {
            null
        } ?: Dial.Reply(false, "", "発信したかどうか分かりません。発信係の携帯の画面を確かめてください")
    }

    private fun open(address: String): Socket {
        val socket = Socket()
        try {
            bind(socket)
            socket.connect(InetSocketAddress(address, port), CONNECT_MS)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return socket
    }

    private fun ask(socket: Socket, request: JSONObject, timeoutMs: Int): Dial.Reply? {
        socket.soTimeout = timeoutMs
        return Dial.ask(socket.getInputStream(), socket.getOutputStream(), code, request)
    }

    private companion object {
        const val THREADS = 127
        /** 眠っている携帯は応じるのが遅い */
        const val CONNECT_MS = 3_000
        const val HELLO_MS = 4_000
        /** 発信係は、電話が動き出すのを見届けてから答える */
        const val DIAL_MS = 15_000
    }
}
