package top.fuxicun.xiaozhou.speedtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectivityTest {

    private fun node(name: String, status: Int, tcp: Long = 0, http: Long = 0) =
        Node(id = name, name = name, address = "1.2.3.4", port = 443).apply {
            pingStatus = status
            tcpPingMs = tcp
            httpPingMs = http
        }

    @Test
    fun gradeLevels() {
        assertEquals(0, ConnectivityLogic.grade(PingStatus.UNKNOWN, 0))
        assertEquals(1, ConnectivityLogic.grade(PingStatus.OK, 80))
        assertEquals(2, ConnectivityLogic.grade(PingStatus.OK, 300))
        assertEquals(3, ConnectivityLogic.grade(PingStatus.OK, 800))
        assertEquals(4, ConnectivityLogic.grade(PingStatus.OK, 2000))
        assertEquals(5, ConnectivityLogic.grade(PingStatus.FAIL, -1))
        assertEquals("不通", ConnectivityLogic.gradeText(PingStatus.FAIL, -1))
        assertEquals("未测", ConnectivityLogic.gradeText(PingStatus.UNKNOWN, 0))
        assertEquals("80ms", ConnectivityLogic.gradeText(PingStatus.OK, 80))
    }

    @Test
    fun onlyOkAndSortByPing() {
        val nodes = listOf(
            node("slow", PingStatus.OK, tcp = 900, http = 950),
            node("dead", PingStatus.FAIL, tcp = -1),
            node("fast", PingStatus.OK, tcp = 60, http = 90),
            node("unknown", PingStatus.UNKNOWN)
        )
        assertEquals(2, ConnectivityLogic.onlyOk(nodes).size)
        val sorted = ConnectivityLogic.sortByPing(nodes)
        assertEquals(listOf("fast", "slow", "unknown", "dead"), sorted.map { it.name })
    }

    @Test
    fun speedQueueSkipsFailed() {
        val nodes = listOf(
            node("a", PingStatus.OK, http = 100),
            node("b", PingStatus.FAIL),
            node("c", PingStatus.UNKNOWN),
            node("d", PingStatus.FAIL)
        )
        val (queue, skipped, hasUntested) = ConnectivityLogic.speedQueue(nodes)
        assertEquals(listOf("a", "c"), queue.map { it.name })
        assertEquals(2, skipped)
        assertTrue(hasUntested)
    }

    @Test
    fun speedQueueAllUntested() {
        val nodes = listOf(node("a", PingStatus.UNKNOWN), node("b", PingStatus.UNKNOWN))
        val (queue, skipped, hasUntested) = ConnectivityLogic.speedQueue(nodes)
        assertEquals(2, queue.size)
        assertEquals(0, skipped)
        assertTrue(hasUntested)
    }

    @Test
    fun speedQueueAllFailed() {
        val nodes = listOf(node("a", PingStatus.FAIL), node("b", PingStatus.FAIL))
        val (queue, skipped, hasUntested) = ConnectivityLogic.speedQueue(nodes)
        assertTrue(queue.isEmpty())
        assertEquals(2, skipped)
        assertFalse(hasUntested)
    }

    @Test
    fun buildBatchInboundsOutboundsRoutingMatch() {
        val nodes = (0 until 3).map { i ->
            Node(id = "n$i", name = "n$i", protocol = "vless", network = "ws",
                security = "tls", address = "1.2.3.$i", port = 443,
                secret = "uuid-$i", sni = "example.com", host = "example.com", path = "/")
        }
        val entries = nodes.mapIndexed { i, n ->
            XrayConfig.BatchEntry(n, 21000 + i, fragmentOn = false, echOn = false)
        }
        val json = com.google.gson.JsonParser.parseString(XrayConfig.buildBatch(entries)).asJsonObject
        val inbounds = json.getAsJsonArray("inbounds")
        val outbounds = json.getAsJsonArray("outbounds")
        val rules = json.getAsJsonObject("routing").getAsJsonArray("rules")
        assertEquals(3, inbounds.size())
        // 3 节点出站 + direct + block
        assertEquals(5, outbounds.size())
        assertEquals(3, rules.size())
        for (i in 0 until 3) {
            assertEquals("in-$i", inbounds[i].asJsonObject.get("tag").asString)
            assertEquals(21000 + i, inbounds[i].asJsonObject.get("port").asInt)
            assertEquals("proxy-$i", outbounds[i].asJsonObject.get("tag").asString)
            val rule = rules[i].asJsonObject
            assertEquals("in-$i", rule.getAsJsonArray("inboundTag")[0].asString)
            assertEquals("proxy-$i", rule.get("outboundTag").asString)
        }
    }
}
