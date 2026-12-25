package dev.arborsm.puddingroot.adb

import android.content.Context
import android.net.nsd.NsdManager
import io.github.muntashirakon.adb.android.AdbMdns
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 用系统 NSD (mDNS) 发现无线调试端口，取代逐个端口试探。
 *
 * 系统在无线调试开启时广播 `_adb-tls-connect._tcp`，每次换端口都会重新广播。
 * 配对对话框打开期间另外广播 `_adb-tls-pairing._tcp`。
 */
object PortDiscovery {
    /** 等待连接端口。[onPort] 每发现一个候选端口回调一次。超时没发现返回 null。 */
    fun awaitConnectPort(ctx: Context, onPort: (Int) -> Unit, timeoutMs: Long): Int? =
        await(ctx, AdbMdns.SERVICE_TYPE_TLS_CONNECT, onPort, timeoutMs)

    /** 等待配对端口（对话框打开期间才有）。 */
    fun awaitPairingPort(ctx: Context, timeoutMs: Long): Int? =
        await(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING, {}, timeoutMs)

    private fun await(ctx: Context, serviceType: String, onPort: (Int) -> Unit, timeoutMs: Long): Int? {
        val found = AtomicInteger(-1)
        val done = CountDownLatch(1)
        val nsd = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        val mdns = AdbMdns(ctx, serviceType) { _, port ->
            if (port > 0 && found.compareAndSet(-1, port)) {
                onPort(port)
                done.countDown()
            }
        }
        mdns.start()
        return try {
            if (done.await(timeoutMs, TimeUnit.MILLISECONDS)) found.get() else null
        } finally {
            mdns.stop()
        }
    }
}
