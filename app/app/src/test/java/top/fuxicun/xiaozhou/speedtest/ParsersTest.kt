package top.fuxicun.xiaozhou.speedtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ParsersTest {

    @Test
    fun vlessWsFragmentEch() {
        val link = "vless://00000000-0000-4000-8000-000000000000@104.17.1.1:443" +
            "?security=tls&type=ws&host=kexues.example.top&sni=kexues.example.top" +
            "&path=%2Fgames%3Fed%3D2560&fp=chrome&alpn=http%2F1.1" +
            "&ech=cloudflare-ech.com%2Bhttps%3A%2F%2Fdns.alidns.com%2Fdns-query" +
            "&fragment=1%2C40-60%2C30-50%2Ctlshello&encryption=none#%E4%BC%98%E9%80%89IP1"
        val node = Parsers.parseLink(link, "test")!!
        assertEquals("vless", node.protocol)
        assertEquals("104.17.1.1", node.address)
        assertEquals(443, node.port)
        assertEquals("ws", node.network)
        assertEquals("kexues.example.top", node.sni)
        assertEquals("kexues.example.top", node.host)
        assertEquals("/games?ed=2560", node.path)
        assertTrue(node.ech.contains("cloudflare-ech.com"))
        assertNotNull(node.fragment)
        assertEquals("tlshello", node.fragment!!.packets)
        assertEquals("40-60", node.fragment!!.length)
        assertEquals("30-50", node.fragment!!.interval)
    }

    @Test
    fun vlessXhttp() {
        val link = "vless://00000000-0000-4000-8000-000000000000@example.com:8443" +
            "?security=tls&type=xhttp&host=a.example.top&sni=a.example.top&path=%2Fxh&mode=stream-one#xh"
        val node = Parsers.parseLink(link, "test")!!
        assertEquals("xhttp", node.network)
        assertEquals(8443, node.port)
        assertEquals("stream-one", node.xhttpMode)
    }

    @Test
    fun trojanGrpc() {
        val link = "trojan://fake-password@1.2.3.4:443?security=tls&type=grpc" +
            "&serviceName=grpc-service&sni=b.example.top#tj"
        val node = Parsers.parseLink(link, "test")!!
        assertEquals("trojan", node.protocol)
        assertEquals("grpc", node.network)
        assertEquals("grpc-service", node.grpcServiceName)
    }

    @Test
    fun shadowsocksWsPlugin() {
        val cred = Base64.getEncoder().encodeToString("aes-256-gcm:fake-password".toByteArray())
        val link = "ss://$cred@5.6.7.8:443?plugin=v2ray-plugin%3Bmode%3Dwebsocket" +
            "%3Bhost%3Dc.example.top%3Bpath%3D%2Fss%3Btls#ss1"
        val node = Parsers.parseLink(link, "test")!!
        assertEquals("ss", node.protocol)
        assertEquals("aes-256-gcm", node.method)
        assertEquals("ws", node.network)
        assertEquals("c.example.top", node.host)
        assertEquals("tls", node.security)
    }

    @Test
    fun vmessLink() {
        val json = """{"v":"2","ps":"vm1","add":"9.9.9.9","port":"443","id":"00000000-0000-4000-8000-000000000000","aid":"0","scy":"auto","net":"ws","host":"d.example.top","path":"/vm","tls":"tls","sni":"d.example.top"}"""
        val link = "vmess://" + Base64.getEncoder().encodeToString(json.toByteArray())
        val node = Parsers.parseLink(link, "test")!!
        assertEquals("vmess", node.protocol)
        assertEquals("9.9.9.9", node.address)
        assertEquals("ws", node.network)
    }

    @Test
    fun wireguardWarp() {
        val link = "wireguard://fakePrivateKey%3D@162.159.192.1:2408" +
            "?publickey=fakePublicKey%3D&address=172.16.0.2%2F32&mtu=1280&reserved=1%2C2%2C3#Warp1"
        val node = Parsers.parseLink(link, "test")!!
        assertEquals("wireguard", node.protocol)
        assertEquals("162.159.192.1", node.address)
        assertEquals(2408, node.port)
        assertEquals("172.16.0.2/32", node.wgAddress)
        assertEquals("1,2,3", node.wgReserved)
    }

    @Test
    fun base64Subscription() {
        val links = listOf(
            "vless://00000000-0000-4000-8000-000000000000@1.1.1.1:443?security=tls&type=ws&sni=e.example.top#a",
            "trojan://fake@2.2.2.2:443?security=tls&type=tcp&sni=e.example.top#b",
            "not-a-link"
        ).joinToString("\n")
        val encoded = Base64.getEncoder().encodeToString(links.toByteArray())
        val result = Parsers.parseAny(encoded, "test")
        assertEquals(2, result.nodes.size)
        assertEquals("base64 订阅", result.format)
    }

    @Test
    fun clashYaml() {
        val yaml = """
            proxies:
              - name: clash-vless
                type: vless
                server: 3.3.3.3
                port: 443
                uuid: 00000000-0000-4000-8000-000000000000
                network: ws
                tls: true
                servername: f.example.top
                ws-opts:
                  path: /clash
                  headers:
                    Host: f.example.top
              - name: clash-warp
                type: wireguard
                server: 162.159.192.1
                port: 2408
                ip: 172.16.0.2/32
                private-key: fakePrivate
                public-key: fakePublic
                mtu: 1280
        """.trimIndent()
        val result = Parsers.parseAny(yaml, "test")
        assertEquals(2, result.nodes.size)
        assertEquals("ws", result.nodes[0].network)
        assertEquals("f.example.top", result.nodes[0].host)
        assertEquals("wireguard", result.nodes[1].protocol)
    }

    @Test
    fun singBoxJson() {
        val json = """
            {"outbounds":[
              {"type":"vless","tag":"sb1","server":"4.4.4.4","server_port":443,
               "uuid":"00000000-0000-4000-8000-000000000000",
               "transport":{"type":"ws","path":"/sb","headers":{"Host":"g.example.top"}},
               "tls":{"enabled":true,"server_name":"g.example.top"}},
              {"type":"direct","tag":"direct"}
            ]}
        """.trimIndent()
        val result = Parsers.parseAny(json, "test")
        assertEquals(1, result.nodes.size)
        assertEquals("4.4.4.4", result.nodes[0].address)
        assertEquals("g.example.top", result.nodes[0].sni)
    }

    @Test
    fun fragmentFormats() {
        val shadowrocket = Parsers.parseFragment("1,40-60,30-50,tlshello")
        assertEquals("40-60", shadowrocket.length)
        assertEquals("30-50", shadowrocket.interval)
        val happ = Parsers.parseFragment("3,1,tlshello")
        assertEquals("tlshello", happ.packets)
        val xray = Parsers.parseFragment("tlshello,100-200,10-20")
        assertEquals("100-200", xray.length)
        assertEquals("10-20", xray.interval)
    }

    @Test
    fun xrayConfigFlatAndFragment() {
        val node = Parsers.parseLink(
            "vless://00000000-0000-4000-8000-000000000000@104.17.1.1:443" +
                "?security=tls&type=ws&host=h.example.top&sni=h.example.top&path=%2Fws" +
                "&fragment=1%2C40-60%2C30-50%2Ctlshello#n1", "test"
        )!!
        val config = XrayConfig.build(node, 10808, fragmentOn = true, echOn = false)
        assertTrue(config.contains("\"protocol\":\"vless\""))
        assertTrue(config.contains("\"address\":\"104.17.1.1\""))
        assertTrue(!config.contains("vnext"))
        assertTrue(config.contains("\"finalmask\""))
        assertTrue(config.contains("\"packets\":\"tlshello\""))
        assertTrue(config.contains("\"lengths\":[\"40-60\"]"))
        assertTrue(config.contains("\"delays\":[\"30-50\"]"))
        assertTrue(config.contains("\"listen\":\"127.0.0.1\""))
        val noFragment = XrayConfig.build(node, 10808, fragmentOn = false, echOn = false)
        assertTrue(!noFragment.contains("finalmask"))
    }

    @Test
    fun versionCompare() {
        assertTrue(compareAppVersion("1.0.1", "1.0.0") > 0)
        assertTrue(compareAppVersion("1.0.0", "1.0.0") == 0)
        assertTrue(compareAppVersion("1.0.0", "1.1.0") < 0)
    }
}
