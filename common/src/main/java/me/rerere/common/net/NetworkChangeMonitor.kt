package me.rerere.common.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.util.Log
import okhttp3.OkHttpClient
import java.lang.ref.WeakReference
import java.net.Inet6Address

private const val TAG = "NetworkChangeMonitor"

/**
 * 网络切换时「先取消 stale in-flight 请求，再清连接池」，修复「切后台期间网络变化 → 旧的 HTTP/2 连接
 * 已死但 socket 未关闭 → 回到前台复用这条死连接 → 请求卡住直到读超时（表现为发消息长时间没反应）」。
 *
 * 为什么两步缺一不可：
 * - [okhttp3.ConnectionPool.evictAll] **只关闭空闲连接**，还挂着 allocation（有 in-flight 请求）的连接不会
 *   被关；HTTP/2 会把新请求 multiplex 到同一条连接上，于是新请求继续挂在死 socket 上直到超时。
 * - 所以先把当前还在跑的请求 `cancel()` 掉，让它们快速失败（调用方通常会自动重试），连接随之变成空闲，
 *   紧接着 `evictAll()` 才能真正把它们清掉，下一条请求就会重新建连，不再复用死连接。
 *
 * 触发时机（都只在「确实变化」时动作，避免换基站 / Wi-Fi 边缘被 capabilities tick 刷爆、把每条
 * keep-alive 连接都杀掉、每个请求都重建 TCP+TLS，见上游同源项目的教训）：
 * 1. 默认网络的 `networkHandle` 真正变化（真正的 Wi-Fi ↔ 蜂窝切换，或断网后恢复）；
 * 2. 当前默认网络的「可用 IPv6」状态变化（IPv6 地址与默认路由往往晚于 `onAvailable` 才就位）；
 * 3. App 回到前台时主动 [recheck]（进程被 cached / doze 期间 NetworkCallback 可能没送达）。
 *
 * 用法：持有长连接 OkHttpClient 的持有方调用 [register] 登记（不再使用时 [unregister]），
 * App 启动时调用一次 [start]，回到前台时调用 [recheck]。
 */
object NetworkChangeMonitor {
    @Volatile
    private var started = false

    @Volatile
    private var callback: ConnectivityManager.NetworkCallback? = null

    /**
     * 上次已处理过的默认网络 handle。`Network.networkHandle` 是某个网络实例的稳定 id，
     * 比较它可避免「系统重新宣告同一个默认网络」时误处理；`onLost` / 没有默认网络时清除，
     * 保证断网恢复后即使拿到相同 handle 也会处理一次。
     */
    @Volatile
    private var lastDefaultHandle: Long? = null

    /** 上一次观测到的「当前默认网络是否有可用 IPv6」；null 表示还没观测过，用于去重触发。 */
    @Volatile
    private var lastUsableIpv6: Boolean? = null

    /** 网络代次：每次因网络变化执行处理时自增，供诊断日志判断「日志跨越了哪次网络切换」。 */
    @Volatile
    private var generationValue: Long = 0

    private val clients: MutableList<WeakReference<OkHttpClient>> = mutableListOf()

    val generation: Long get() = generationValue

    /** 登记一个 client，网络切换时取消它的 in-flight 请求并清理连接池。可随时调用。 */
    fun register(client: OkHttpClient) {
        synchronized(clients) {
            clients.removeAll { it.get() == null }
            if (clients.none { it.get() === client }) {
                clients.add(WeakReference(client))
            }
        }
    }

    /** 撤销登记（client 生命周期结束时调用，避免弱引用里留下已废弃的 client）。 */
    fun unregister(client: OkHttpClient) {
        synchronized(clients) {
            clients.removeAll { it.get() == null || it.get() === client }
        }
    }

    /** App 启动时调用一次。需要 ACCESS_NETWORK_STATE 权限。 */
    fun start(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            val connectivityManager =
                context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                        as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val handle = network.networkHandle
                    val prev = lastDefaultHandle
                    if (prev == null) {
                        // 首次注册时系统会回调当前默认网络，只记录不处理
                        lastDefaultHandle = handle
                        return
                    }
                    if (handle != prev) {
                        lastDefaultHandle = handle
                        // 换了网络，IPv6 可用性需要重新观测，先清掉去重状态
                        lastUsableIpv6 = null
                        Log.i(
                            TAG,
                            "default network changed ($prev -> $handle), " +
                                "cancelling stale calls and evicting pools (gen=${generationValue + 1})"
                        )
                        handleNetworkChanged()
                    }
                }

                override fun onLost(network: Network) {
                    // 默认网络断开：清掉记录，让恢复后（onAvailable）一定处理一次
                    if (network.networkHandle == lastDefaultHandle) {
                        lastDefaultHandle = null
                        lastUsableIpv6 = null
                    }
                    // 这里只清空闲连接，不取消 in-flight 请求：新旧网络交替时 onLost 可能晚于新网络的
                    // onAvailable 到达，此时还在跑的请求可能已经跑在新连接上了，取消会误伤正常请求
                    Log.i(TAG, "default network lost: $network, evicting idle connections")
                    evictIdleConnections()
                }

                override fun onLinkPropertiesChanged(
                    network: Network,
                    linkProperties: LinkProperties,
                ) {
                    // IPv6 地址与默认路由往往在 onAvailable 之后才下发，这里补一次检查
                    val usable = linkProperties.hasUsableIpv6()
                    if (lastDefaultHandle != network.networkHandle) {
                        // 还没记录到该网络（首次注册时 onAvailable 尚未到达），只记录不处理
                        lastUsableIpv6 = usable
                        return
                    }
                    val prev = lastUsableIpv6
                    if (prev == null) {
                        lastUsableIpv6 = usable
                        return
                    }
                    if (prev != usable) {
                        lastUsableIpv6 = usable
                        Log.i(
                            TAG,
                            "ipv6 availability changed on default network ($prev -> $usable), " +
                                "cancelling stale calls and evicting pools (gen=${generationValue + 1})"
                        )
                        handleNetworkChanged()
                    }
                }
            }
            runCatching {
                connectivityManager.registerDefaultNetworkCallback(cb)
                callback = cb
                started = true
            }.onFailure {
                Log.e(TAG, "registerDefaultNetworkCallback failed", it)
            }
        }
    }

    /**
     * 主动复查当前默认网络：App 回到前台时调用。
     * 进程被 cached / doze 期间 NetworkCallback 可能没有送达，单靠回调会漏掉「切后台时换了网络」，
     * 表现为回前台后第一条消息仍然复用死连接。
     */
    fun recheck(context: Context) {
        val connectivityManager =
            context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                    as? ConnectivityManager ?: return
        val handle = currentDefaultNetworkHandle(connectivityManager)
        val prev = lastDefaultHandle
        if (handle == null) {
            // 当前没有默认网络（飞行模式 / 断网）：清掉记录，恢复后 onAvailable 一定会处理一次
            if (prev != null) {
                lastDefaultHandle = null
                lastUsableIpv6 = null
                Log.i(TAG, "recheck: no default network, resetting recorded handle ($prev)")
            }
            return
        }
        if (prev == null) {
            // 首次记录，只记录不处理
            lastDefaultHandle = handle
            lastUsableIpv6 = null
            return
        }
        if (handle != prev) {
            lastDefaultHandle = handle
            lastUsableIpv6 = null
            Log.i(
                TAG,
                "recheck: default network changed ($prev -> $handle), " +
                    "cancelling stale calls and evicting pools (gen=${generationValue + 1})"
            )
            handleNetworkChanged()
        }
    }

    /** 取消所有已登记 client 上的 in-flight 请求，再清理因此变空闲的连接。 */
    private fun handleNetworkChanged() {
        generationValue = generationValue + 1
        val clients = snapshotClients()
        clients.forEach { client ->
            // 网络已变，这条 client 上还在跑的请求大概率挂在已死的 socket 上；
            // 先取消让它们快速失败（而不是等 readTimeout），连接随之变空闲
            runCatching {
                client.dispatcher.runningCalls().toList().forEach { call -> call.cancel() }
            }.onFailure { Log.w(TAG, "cancel running calls failed", it) }
            // 再清掉因此变空闲的连接，避免新请求复用到死连接（HTTP/2 会 multiplex 到同一条）
            runCatching { client.connectionPool.evictAll() }
                .onFailure { Log.w(TAG, "evictAll failed", it) }
        }
    }

    /** 只清空闲连接（不动 in-flight 请求），用于 onLost 这种「新旧网络可能交替」的场景。 */
    private fun evictIdleConnections() {
        snapshotClients().forEach { client ->
            runCatching { client.connectionPool.evictAll() }
                .onFailure { Log.w(TAG, "evictAll failed", it) }
        }
    }

    private fun snapshotClients(): List<OkHttpClient> = synchronized(clients) {
        clients.removeAll { it.get() == null }
        clients.mapNotNull { it.get() }
    }

    /**
     * 当前默认网络的 handle。
     *
     * 注意：ConnectivityManager.getDefaultNetwork() 是 @SystemApi / @hide，公开 SDK 里不可用，
     * 这里只能用公开的 getActiveNetwork()。对本用途足够：我们要判断的是「默认网络是否换了」，
     * 而 activeNetwork 就是系统给本应用分配的那个默认网络。
     */
    @Suppress("DEPRECATION")
    private fun currentDefaultNetworkHandle(
        connectivityManager: ConnectivityManager,
    ): Long? {
        val network = connectivityManager.activeNetwork
        return network?.networkHandle
    }

    /**
     * 这个 [LinkProperties] 是否有「可用 IPv6」：存在非 link-local、非 loopback 的 IPv6 地址，
     * 并且存在 IPv6 的默认路由。两者缺一，走 IPv6 都会失败或绕远路。
     */
    private fun LinkProperties.hasUsableIpv6(): Boolean {
        val hasGlobalIpv6Address = linkAddresses.any { linkAddress ->
            val address = linkAddress.address
            address is Inet6Address && !address.isLoopbackAddress && !address.isLinkLocalAddress
        }
        if (!hasGlobalIpv6Address) return false
        return routes.any { route ->
            route.isDefaultRoute && route.destination.address is Inet6Address
        }
    }
}
