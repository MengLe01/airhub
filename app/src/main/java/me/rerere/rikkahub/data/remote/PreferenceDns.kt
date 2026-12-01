package me.rerere.rikkahub.data.remote

import me.rerere.rikkahub.data.datastore.SettingsStore
import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress

/**
 * 按「是否只使用 IPv4」设置调整 DNS 解析结果。
 *
 * 背景（OkHttp 5.x）：`fastFallback`（Happy Eyeballs）默认开启，`RouteSelector` 会用
 * `partition { it is Inet6Address }` + `interleave(ipv6, ipv4)` 重排候选路由，
 * **永远把 IPv6 排在前面，与自定义 [Dns] 返回的顺序无关**。所以「把 IPv4 排前面」这类排序干预
 * 是空转的，真正能改变行为的只有**过滤**。
 *
 * - 设置开启（默认）：过滤掉 IPv6 地址，只用 IPv4。用于应对「网络下发了 IPv6 地址和默认路由，
 *   但 IPv6 实际不通」这类黑洞网络 —— 此时 Happy Eyeballs 会先试 IPv6 再回落，代价是白等一轮。
 * - 设置关闭：不干预，原样返回系统解析结果，由系统与 Happy Eyeballs 决定。
 *
 * 只作用于 AI 请求的 OkHttpClient（聊天 + 额度查询），不影响搜索 / 其他网络。
 */
class PreferenceDns(
    private val settingsStore: SettingsStore,
    private val delegate: Dns = Dns.SYSTEM,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (!settingsStore.settingsFlow.value.networkSetting.alwaysIpv4) return addresses
        return decideAddresses(addresses = addresses, alwaysIpv4 = true)
    }
}

/**
 * 解析结果处理（纯函数，便于 JVM 单测；不触碰任何 Android API）。
 *
 * 开启过滤后若一个 IPv4 都没有（纯 IPv6 主机），退回原结果而不是返回空列表 ——
 * 返回空列表会让 OkHttp 直接抛 `UnknownHostException`，比连不上更糟。
 */
internal fun decideAddresses(
    addresses: List<InetAddress>,
    alwaysIpv4: Boolean,
): List<InetAddress> {
    if (!alwaysIpv4) return addresses
    return addresses.filterIsInstance<Inet4Address>().ifEmpty { addresses }
}
