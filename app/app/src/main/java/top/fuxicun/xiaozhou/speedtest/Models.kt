package top.fuxicun.xiaozhou.speedtest

/** TLS 分片参数（翻译自订阅 fragment 参数或面板 Shadowrocket 档） */
data class FragmentSpec(
    var packets: String = "tlshello",
    var length: String = "40-60",
    var interval: String = "30-50"
) {
    fun describe(): String = "分片 $packets/$length/$interval"
}

/**
 * 一个节点。secret 字段（UUID/密码/私钥）只存 APP 私有存储，
 * 界面与日志绝不显示明文。
 */
data class Node(
    var id: String = "",
    var name: String = "",
    var protocol: String = "",          // vless/trojan/ss/vmess/wireguard/socks/http
    var address: String = "",
    var port: Int = 443,
    var secret: String = "",            // uuid 或密码（不显示）
    var method: String = "",            // ss 加密方式 / vmess 加密
    var alterId: Int = 0,
    var flow: String = "",
    var network: String = "tcp",        // tcp/ws/xhttp/grpc/httpupgrade
    var security: String = "tls",       // tls/none/reality
    var sni: String = "",
    var host: String = "",
    var path: String = "",
    var alpn: String = "",
    var fingerprint: String = "",
    var ech: String = "",               // ECH 参数原文（域名+DoH 或 base64）
    var fragment: FragmentSpec? = null, // 订阅自带分片参数
    var allowInsecure: Boolean = false,
    var realityPublicKey: String = "",
    var realityShortId: String = "",
    var grpcServiceName: String = "",
    var xhttpMode: String = "",
    var xmux: String = "",
    // WireGuard (Warp)
    var wgPrivateKey: String = "",
    var wgPublicKey: String = "",
    var wgAddress: String = "",         // 逗号分隔，如 172.16.0.2/32,fd01::2/128
    var wgMtu: Int = 1280,
    var wgReserved: String = "",
    // socks/http 账号
    var username: String = "",
    var source: String = "",            // 来源订阅名/手动导入
    var lastStableMBps: Double = -1.0,  // 上次稳定平均，用于排序
    var lastTestAt: Long = 0,
    // 连通性测试结果（v1.0.1 新增，旧数据缺字段时为 0=未测）
    var pingStatus: Int = 0,            // 0未测 1通 2不通
    var tcpPingMs: Long = 0,            // TCP Ping 耗时，<=0 未测/不通
    var httpPingMs: Long = 0,           // 真连接延迟，<=0 未测/不通
    var pingCheckedAt: Long = 0,
    var pingExitIp: String = "",
    var pingFailReason: String = ""     // 不通原因简述（超时/拒绝/握手失败…）
) {
    // 实时状态（不持久化）：0 无 1 排队中 2 测连接中 3 测速中 4 测速完成 5 测速失败
    @Transient var liveState: Int = 0
    @Transient var liveSpeedMBps: Double = 0.0
    @Transient var liveNote: String = ""

    fun title(): String = if (name.isNotBlank()) name else "$address:$port"
    fun subtitle(): String {
        val parts = mutableListOf<String>()
        parts.add(protocol.uppercase())
        if (network.isNotBlank() && protocol != "wireguard") parts.add(network.uppercase())
        if (sni.isNotBlank()) parts.add("SNI $sni")
        return parts.joinToString(" · ")
    }
    fun endpoint(): String = "$address:$port"
    /** 去重键（不含 secret 明文展示，仅内部比较） */
    fun dedupeKey(): String =
        listOf(protocol, address.lowercase(), port.toString(), network, sni.lowercase(), host.lowercase(), path, secret)
            .joinToString("|")
}

data class Subscription(
    var id: String = "",
    var name: String = "",
    var url: String = "",
    var updatedAt: Long = 0,
    var nodeCount: Int = 0,         // 列表中实际节点数（去重后）
    var dupCount: Int = 0           // 订阅中重复条目数（已合并，明示给用户）
)

data class HistoryRecord(
    var id: Long = 0,
    var time: Long = 0,
    var nodeName: String = "",
    var address: String = "",
    var port: Int = 0,
    var protocol: String = "",
    var network: String = "",
    var sni: String = "",
    var fragmentOn: Boolean = false,
    var echOn: Boolean = false,
    var sourceName: String = "",
    var connections: Int = 0,
    var maxMBps: Double = 0.0,
    var stableMBps: Double = 0.0,
    var avgMBps: Double = 0.0,
    var downloadedMB: Double = 0.0,
    var durationSec: Double = 0.0,
    var latencyMinMs: Long = -1,
    var latencyMedianMs: Long = -1,
    var exitIp: String = "",
    var exitLoc: String = "",
    var exitColo: String = "",
    var error: String = "",
    var stopReason: String = "",       // 停止原因（时长到/流量上限/用户停止…）
    var limitDurationSec: Int = 0,     // 本次参数：时长上限
    var limitCapMB: Int = 0            // 本次参数：流量上限
) {
    fun copyText(): String {
        val sb = StringBuilder()
        sb.append("【小周节点测速】").append(nodeName).append('\n')
        sb.append("地址：").append(address).append(':').append(port)
            .append("（").append(protocol.uppercase())
        if (network.isNotBlank()) sb.append('+').append(network.uppercase())
        sb.append("）")
        if (sni.isNotBlank()) sb.append(" SNI：").append(sni)
        sb.append('\n')
        sb.append("分片：").append(if (fragmentOn) "开" else "关")
            .append(" ECH：").append(if (echOn) "开" else "关")
            .append(" 测速源：").append(sourceName)
            .append(" 连接数：").append(connections).append('\n')
        if (error.isNotBlank()) {
            sb.append("结果：失败（").append(error).append("）")
        } else {
            sb.append("最大 ").append(fmt(maxMBps)).append(" MB/s")
                .append("｜稳定平均 ").append(fmt(stableMBps)).append(" MB/s")
                .append("｜平均 ").append(fmt(avgMBps)).append(" MB/s").append('\n')
            sb.append("下载 ").append(fmt(downloadedMB)).append(" MB / ")
                .append(fmt(durationSec)).append(" 秒")
            if (limitDurationSec > 0) {
                sb.append("\n参数：时长 ").append(limitDurationSec).append("秒 · 连接 ")
                    .append(connections).append(" · 上限 ").append(limitCapMB).append("MB")
            }
            if (stopReason.isNotBlank()) sb.append("\n停止原因：").append(stopReason)
            if (latencyMinMs >= 0) sb.append("｜延迟 最小 ").append(latencyMinMs)
                .append("ms 中位 ").append(latencyMedianMs).append("ms")
            sb.append('\n')
            if (exitIp.isNotBlank()) {
                sb.append("出口：").append(exitIp)
                if (exitLoc.isNotBlank()) sb.append(' ').append(exitLoc)
                if (exitColo.isNotBlank()) sb.append(" 机房 ").append(exitColo)
                sb.append("（出口 IP 不等于 address 入口 IP）")
            }
        }
        return sb.toString()
    }
    companion object {
        fun fmt(v: Double): String = String.format("%.2f", v)
    }
}

data class AppSettings(
    // 单节点测速默认
    var durationSec: Int = 20,
    var connections: Int = 4,
    var capMB: Int = 200,
    // 批量测速默认（更省流量）
    var batchDurationSec: Int = 10,
    var batchConnections: Int = 4,
    var batchCapMB: Int = 50,
    var sourceIndex: Int = 0,           // 0 Cloudflare 1 东京 2 自定义
    var customUrl: String = "",
    var fragmentMode: Int = 0,          // 0 自动(按订阅) 1 开 2 关
    var echMode: Int = 0,               // 0 按订阅 1 强制关
    var batchFragmentCompare: Boolean = false,
    var autoCheckUpdate: Boolean = true,
    var connectivityMode: Int = 0,      // 连通性测试模式 0 TCP+真连接 1 仅TCP 2 仅真连接（记住上次选择）
    var connectivityConcurrency: Int = 16 // 真连接并发数（单核心多出站，一批并发）
)

/** 版本号比较：a>b 返回正数 */
fun compareAppVersion(a: String, b: String): Int {
    val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
    val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val x = pa.getOrElse(i) { 0 }
        val y = pb.getOrElse(i) { 0 }
        if (x != y) return x.compareTo(y)
    }
    return 0
}
