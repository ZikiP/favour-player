package com.ziki.favourplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 局域网同步的纯逻辑：地址裁决、网段推导、主机枚举。 */
class LanSyncTest {

    @Test
    fun `局域网可达时用局域网地址`() {
        val raw = PullConfig(
            url = "https://node.ts.net/favour",
            token = "t",
            lanUrl = "http://192.168.1.10:8789",
        )
        assertEquals("http://192.168.1.10:8789", SyncEndpoint.chooseBase(raw, true))
    }

    @Test
    fun `局域网不可达时回退外网地址`() {
        val raw = PullConfig(
            url = "https://node.ts.net/favour",
            token = "t",
            lanUrl = "http://192.168.1.10:8789",
        )
        assertEquals("https://node.ts.net/favour", SyncEndpoint.chooseBase(raw, false))
    }

    @Test
    fun `没填局域网地址时始终用外网`() {
        val raw = PullConfig(url = "https://node.ts.net/favour/", token = "t")
        assertEquals("https://node.ts.net/favour", SyncEndpoint.chooseBase(raw, true))
        assertEquals("https://node.ts.net/favour", SyncEndpoint.chooseBase(raw, false))
    }

    @Test
    fun `裁决结果去掉末尾斜杠`() {
        val raw = PullConfig(url = "https://node.ts.net/favour/", token = "t", lanUrl = "http://192.168.1.10:8789/")
        assertEquals("http://192.168.1.10:8789", SyncEndpoint.chooseBase(raw, true))
    }

    @Test
    fun `从24网段枚举出254个主机地址`() {
        val hosts = LanDiscovery.hostsIn("192.168.1.0/24")
        assertEquals(254, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertTrue("192.168.1.0" !in hosts)
        assertTrue("192.168.1.255" !in hosts)
    }

    @Test
    fun `非法网段返回空列表`() {
        assertTrue(LanDiscovery.hostsIn("bad").isEmpty())
    }

    @Test
    fun `家庭WiFi网卡推导出网段`() {
        assertEquals("192.168.31.0/24", LanDiscovery.subnetOf("WLAN 2", "192.168.31.141"))
    }

    @Test
    fun `排除FlClash与Tailscale虚拟网卡`() {
        assertEquals(null, LanDiscovery.subnetOf("FlClash", "172.29.0.1"))
        assertEquals(null, LanDiscovery.subnetOf("Tailscale", "100.116.1.8"))
        assertEquals(null, LanDiscovery.subnetOf("Meta Tunnel", "172.29.0.1"))
    }

    @Test
    fun `排除CGNAT与代理虚构地址段`() {
        assertEquals(null, LanDiscovery.subnetOf("eth0", "100.64.1.2"))
        assertEquals(null, LanDiscovery.subnetOf("eth0", "198.18.0.1"))
        assertEquals(null, LanDiscovery.subnetOf("eth0", "8.8.8.8"))
    }
}
