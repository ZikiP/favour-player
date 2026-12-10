package com.ziki.favourplayer

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 在局域网里找到 favour-sync 服务。
 *
 * 只扫本机各网卡所在的 /24 网段，端口固定 8789（和 start.ps1 一致）。
 * 对每个开放端口再请求 /api/health 确认是自家中转服务，避免误连到别的程序。
 *
 * 纯 Java 网络 API，不依赖 Android，便于 JVM 单测。扫描整体限时 5 秒，
 * 线程池并发，失败的地址短超时即放弃。
 */
object LanDiscovery {

    internal const val PORT = 8789
    private const val CONNECT_TIMEOUT_MS = 220
    private const val READ_TIMEOUT_MS = 400
    private const val THREADS = 48
    private const val TOTAL_BUDGET_MS = 5_000L

    /** 从网卡列表推导出待扫的 /24 网段，形如 192.168.1.0/24。 */
    internal fun localSubnets(interfaces: List<NetworkInterface> = allInterfaces()): List<String> {
        val subnets = mutableListOf<String>()
        for (nif in interfaces) {
            if (nif.isLoopback || nif.isVirtual || !nif.isUp) continue
            val name = (nif.displayName ?: nif.name).lowercase()
            val addresses = nif.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address !is Inet4Address) continue
                if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isAnyLocalAddress) {
                    continue
                }
                subnetOf(name, address.hostAddress ?: continue)?.let(subnets::add)
            }
        }
        return subnets.distinct()
    }

    /**
     * 纯函数：一张网卡名 + 一个 IPv4，判断是否值得扫，返回其 /24 网段。
     * 单独抽出来便于单测锁住「排除 FlClash / Tailscale 虚拟网卡」的口径。
     */
    internal fun subnetOf(interfaceName: String, ip: String): String? {
        val name = interfaceName.lowercase()
        // 双保险：TUN 类虚拟网卡（FlClash / Tailscale / Meta Tunnel 等）
        // 在某些系统上 isVirtual 返回 false，再按名字排除一次。
        if (listOf("flclash", "clash", "tailscale", "tunnel", "tun", "vpn", "wsl", "docker")
            .any { name.contains(it) }
        ) {
            return null
        }
        val parts = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return null
        val (a, b, c) = parts
        // 跳过 Tailscale CGNAT 段和 fclash TUN 常用的 198.18/15，
        // 这两个都不是真正的家庭局域网。
        if (a == 100 && b in 64..127) return null
        if (a == 198 && (b == 18 || b == 19)) return null
        val private = (a == 192 && b == 168) || a == 10 || (a == 172 && b in 16..31)
        return if (private) "$a.$b.$c.0/24" else null
    }

    /** /24 网段内除网络号和广播外的全部主机地址。 */
    internal fun hostsIn(subnet: String): List<String> {
        val parts = subnet.removeSuffix("/24").split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return emptyList()
        return (1..254).map { "${parts[0]}.${parts[1]}.${parts[2]}.$it" }
    }

    /** 发起扫描，返回确认可用的服务地址列表（形如 http://192.168.1.10:8789）。 */
    fun discover(): List<String> {
        val hosts = localSubnets().flatMap(::hostsIn)
        if (hosts.isEmpty()) return emptyList()

        val deadline = System.currentTimeMillis() + TOTAL_BUDGET_MS
        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            val tasks = hosts.map { host -> Callable { probe(host, deadline) } }
            val futures = tasks.map { pool.submit(it) }
            return futures.mapNotNull { future ->
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return@mapNotNull null
                runCatching { future.get(remaining, TimeUnit.MILLISECONDS) }
                    .getOrNull()
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** 先探端口，再发一个最简 HTTP 请求验证 /api/health。 */
    internal fun probe(host: String, deadline: Long): String? {
        if (System.currentTimeMillis() >= deadline) return null
        if (!portOpen(host)) return null
        if (!healthOk(host)) return null
        return "http://$host:$PORT"
    }

    private fun portOpen(host: String): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, PORT), CONNECT_TIMEOUT_MS)
            true
        }
    }.getOrDefault(false)

    private fun healthOk(host: String): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, PORT), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            socket.getOutputStream().write(
                "GET /api/health HTTP/1.1\r\nHost: $host:$PORT\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII),
            )
            socket.getOutputStream().flush()
            val response = socket.getInputStream().bufferedReader(Charsets.US_ASCII).use { reader ->
                val text = StringBuilder()
                repeat(64) {
                    val line = reader.readLine() ?: return@repeat
                    text.append(line).append('\n')
                }
                text.toString()
            }
            val statusOk = response.startsWith("HTTP/1.1 200") || response.startsWith("HTTP/1.0 200")
            statusOk && Regex(""""ok"\s*:\s*true""").containsMatchIn(response)
        }
    }.getOrDefault(false)

    private fun allInterfaces(): List<NetworkInterface> =
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
}
