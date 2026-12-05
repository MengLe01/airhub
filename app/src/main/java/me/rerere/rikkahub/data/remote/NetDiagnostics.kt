package me.rerere.rikkahub.data.remote

import me.rerere.common.android.Logging
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.atomic.AtomicLong

/**
 * 网络诊断：把 OkHttp 请求的关键生命周期事件写进应用内日志（[Logging]），在 Logs 页面查看。
 *
 * 主要用于定位「复用了一条已经失效的连接」：连接池里的连接看起来都是好的，但闲置太久之后
 * 中间的 NAT / 防火墙 / AP 可能已经把它的状态丢掉，也不会有 FIN/RST 通知我们，于是请求写进
 * 空气、只能干等读超时。日志里 `reused=true idle=144000ms` 这种一行就能定性。
 *
 * 开关与「记录请求」（Logging.isRequestLoggingEnabled，Logs 页面可切换）共用，运行时生效，
 * debug / release 构建都可用；关闭时 listener 返回 EventListener.NONE，几乎零开销。
 */
object NetDiagnostics {
    /**
     * 是否启用：跟随 Logs 页面的「记录请求」开关，运行时切换。
     * 不依赖 BuildConfig.DEBUG，release 包里打开开关同样可以记录。
     */
    val enabled: Boolean get() = Logging.isRequestLoggingEnabled()

    fun factoryFor(clientRef: () -> OkHttpClient): EventListener.Factory = EventListener.Factory {
        if (enabled) DiagListener(clientRef()) else EventListener.NONE
    }

    private fun log(tag: String, message: String) {
        if (enabled) Logging.log("NetDiag", "[$tag] $message")
    }

    private val callSeq = AtomicLong(0)

    /**
     * 每条连接上次「用完」的时刻，用来在复用连接时算出它闲置了多久。
     *
     * 这个数字是排查「发出去没有任何回应、直到读超时才失败」的关键：连接池里的连接看起来都是好的，
     * 但闲置太久之后，中间的 NAT / 防火墙 / AP 可能已经把它的状态丢掉，也不会有 FIN/RST 通知我们，
     * 于是请求写进空气、只能干等读超时。日志里 `reused=true idle=144s` 基本就能定性。
     *
     * 键是 OkHttp 的 Connection，池里移除后可被回收，用弱引用避免长期持有。
     */
    private val lastUsedAt =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<Connection, Long>())

    /** 记录连接此刻刚被用完（变回空闲）。 */
    private fun markIdle(connection: Connection, nowMillis: Long = System.currentTimeMillis()) {
        if (!enabled) return
        lastUsedAt[connection] = nowMillis
    }

    /** 取出该连接闲置了多久（毫秒），并把它重新标记为「正被占用」。第一次见到返回 null。 */
    private fun takeIdleMillis(connection: Connection, nowMillis: Long): Long? {
        val previous = lastUsedAt.put(connection, nowMillis) ?: return null
        return (nowMillis - previous).coerceAtLeast(0)
    }

    private class DiagListener(private val client: OkHttpClient) : EventListener() {
        private val id: Long = callSeq.incrementAndGet()
        private var host: String? = null
        private var method: String = "?"
        private var callStartAt: Long = 0

        /** 这次 call 是否自己新建过连接；用来判断 connectionAcquired 拿到的是新建还是复用的连接。 */
        private var hasConnected = false

        /** dnsStart 的时间点，用于在 dnsEnd 里算出纯 DNS 解析耗时。 */
        private var dnsStartAt: Long = 0

        private fun emit(event: String, extra: String = "") {
            val elapsed = if (callStartAt > 0) (System.currentTimeMillis() - callStartAt) else 0
            val line = "#$id $method ${host ?: "?"} $event" +
                (if (extra.isNotEmpty()) " $extra" else "") +
                " | +${elapsed}ms pool=${client.connectionPool.connectionCount()}"
            log("Call", line)
        }

        override fun callStart(call: Call) {
            callStartAt = System.currentTimeMillis()
            host = call.request().url.host
            method = call.request().method
            emit("start")
        }

        override fun dnsStart(call: Call, domainName: String) {
            dnsStartAt = System.currentTimeMillis()
            emit("dnsStart", "domain=$domainName")
        }

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            // 只记耗时和地址个数：具体地址族在排查连接失效时没有用，还会把日志刷得很长
            val dnsCost = if (dnsStartAt > 0) System.currentTimeMillis() - dnsStartAt else 0
            emit("dnsEnd", "domain=$domainName addrs=${inetAddressList.size} dns=${dnsCost}ms")
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            // 出现过 connectStart 说明这条 call 需要新建连接（而不是复用）
            hasConnected = true
            emit(
                "connectStart",
                "addr=${inetSocketAddress.hostString}:${inetSocketAddress.port} proxy=${proxy.type()}"
            )
        }

        override fun secureConnectStart(call: Call) {
            emit("tlsStart")
        }

        override fun connectFailed(
            call: Call,
            inetSocketAddress: InetSocketAddress,
            proxy: Proxy,
            protocol: okhttp3.Protocol?,
            ioe: IOException,
        ) {
            emit(
                "connectFAILED",
                "addr=${inetSocketAddress.hostString} proto=${protocol ?: "?"} " +
                    "${ioe.javaClass.simpleName}:${ioe.message}"
            )
        }

        override fun connectionAcquired(call: Call, connection: Connection) {
            val route = connection.route()
            val socketAddress = route.socketAddress
            // 同一 call 内先看有没有出现过 connectStart：没有 = 直接命中连接池（复用）
            val reused = !hasConnected
            // 复用连接时带上它闲置了多久：reused=true 且 idle 很大的那种，正是「写进空气」的嫌疑犯
            val idle = takeIdleMillis(connection, System.currentTimeMillis())
                ?.let { " idle=${it}ms" }
                .orEmpty()
            emit(
                "connAcquired",
                "reused=$reused route=$socketAddress$idle proto=${connection.protocol()}"
            )
        }

        override fun connectionReleased(call: Call, connection: Connection) {
            markIdle(connection)
        }

        override fun responseHeadersStart(call: Call) {
            val ttfb = if (callStartAt > 0) System.currentTimeMillis() - callStartAt else 0
            emit("headersStart", "ttfb=${ttfb}ms")
        }

        override fun responseFailed(call: Call, ioe: IOException) {
            emit("responseFAILED", "${ioe.javaClass.simpleName}:${ioe.message}")
        }

        override fun callEnd(call: Call) {
            emit("END")
        }

        override fun callFailed(call: Call, ioe: IOException) {
            emit("FAILED", "${ioe.javaClass.simpleName}:${ioe.message}")
        }

        override fun canceled(call: Call) {
            emit("CANCELED")
        }
    }
}
