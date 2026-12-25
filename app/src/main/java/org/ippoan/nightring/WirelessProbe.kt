package org.ippoan.nightring

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ワイヤレスデバッグの設定が ON でも、OS の待ち受けが止まっていることがある。設定の値では分からないので、
 * PC と同じように Wi-Fi の名乗りから自分を探し、そのポートにつないでみる。
 */
object WirelessProbe {
    private const val TYPE = "_adb-tls-connect._tcp"
    private const val FIND_MS = 10_000L
    private const val TRIES = 2
    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean()

    /** 設定が ON なのに待ち受けていない。この携帯で一度も見つけられていないうちは、探し方のせいかもしれないので true にしない */
    @Volatile var dead = false
        private set
    val listeners = CopyOnWriteArraySet<() -> Unit>()

    /** @param delayMs ON にした直後は、待ち受けが始まるまで数秒かかる */
    fun check(ctx: Context, delayMs: Long = 3_000) {
        val app = ctx.applicationContext
        if (!WirelessController.supported) return
        if (!WirelessController.isOn(app)) return report(false)
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                SystemClock.sleep(delayMs)
                run(app)
            } catch (e: RuntimeException) {
                Log.w(TAG, "wireless probe", e)
            } finally {
                running.set(false)
            }
        }, "wireless-probe").start()
    }

    private fun run(ctx: Context) {
        var live: Boolean? = null
        for (i in 1..TRIES) {
            if (!WirelessController.isOn(ctx)) return report(false)
            live = listening(ctx)
            if (live != false) break
        }
        if (!WirelessController.isOn(ctx)) return report(false)
        Log.i(TAG, "wireless listening: $live")
        val store = Store(ctx)
        if (live == true) store.wirelessSeen = true
        report(live == false && store.wirelessSeen)
        if (dead) main.post { WirelessController.revive(ctx) }
    }

    private fun report(value: Boolean) {
        if (dead == value) return
        dead = value
        main.post { listeners.forEach { it() } }
    }

    /** @return 確かめられなければ null */
    private fun listening(ctx: Context): Boolean? {
        val wifi = DialerLink.wifi(ctx) ?: return null
        val nsd = ctx.getSystemService(NsdManager::class.java) ?: return null
        val found = LinkedBlockingQueue<NsdServiceInfo>()
        val failed = AtomicBoolean()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { found.add(info) }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = failed.set(true)
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            val end = SystemClock.elapsedRealtime() + FIND_MS
            while (true) {
                val left = end - SystemClock.elapsedRealtime()
                val info = (if (left > 0) found.poll(left, TimeUnit.MILLISECONDS) else null)
                    ?: return if (failed.get()) null else false
                val r = resolve(nsd, info) ?: continue
                @Suppress("DEPRECATION")
                if (r.host in wifi.all && opens(wifi, r.port)) return true
            }
        } finally {
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (e: IllegalArgumentException) {
                // 始められなかった
            }
        }
    }

    private fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
        val answer = CompletableFuture<NsdServiceInfo?>()
        @Suppress("DEPRECATION") // 後継は Android 14 から
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(r: NsdServiceInfo) { answer.complete(r) }
            override fun onResolveFailed(r: NsdServiceInfo, error: Int) { answer.complete(null) }
        })
        return try { answer.get(3, TimeUnit.SECONDS) } catch (e: TimeoutException) { null }
    }

    private fun opens(wifi: DialerLink.Wifi, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(wifi.address, port), 2_000) }
        true
    } catch (e: IOException) {
        false
    }
}
