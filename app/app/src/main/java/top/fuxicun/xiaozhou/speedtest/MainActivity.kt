package top.fuxicun.xiaozhou.speedtest

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var store: Store
    private var nodes: MutableList<Node> = mutableListOf()
    private var subscriptions: MutableList<Subscription> = mutableListOf()
    private var history: MutableList<HistoryRecord> = mutableListOf()
    private lateinit var settings: AppSettings

    private val selectedIds = mutableSetOf<String>()
    private var currentNodeId: String = ""
    private val engine = Engine()
    @Volatile private var testing = false
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var contentFrame: FrameLayout
    private lateinit var pages: List<View>
    private lateinit var navButtons: List<Button>

    // 节点页控件
    private lateinit var nodeListLayout: LinearLayout
    private lateinit var searchEdit: EditText
    private lateinit var protocolSpinner: Spinner
    private lateinit var networkSpinner: Spinner
    private lateinit var sortSpinner: Spinner
    private lateinit var subListLayout: LinearLayout
    private lateinit var nodeCountText: TextView

    // 测速页控件
    private lateinit var currentNodeText: TextView
    private lateinit var phaseText: TextView
    private lateinit var liveText: TextView
    private lateinit var resultText: TextView
    private lateinit var curveView: CurveView
    private lateinit var sourceSpinner: Spinner
    private lateinit var durationEdit: EditText
    private lateinit var connectionsEdit: EditText
    private lateinit var capEdit: EditText
    private lateinit var fragmentSpinner: Spinner
    private lateinit var echSpinner: Spinner
    private lateinit var compareCheck: CheckBox
    private var lastResultCopy: String = ""

    // 历史页控件
    private lateinit var historyLayout: LinearLayout
    private lateinit var historyFilterEdit: EditText
    private lateinit var compareText: TextView

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(SpeedApp.wrapChinese(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        nodes = store.nodes
        subscriptions = store.subscriptions
        history = store.history
        settings = store.settings
        if (nodes.isNotEmpty()) currentNodeId = nodes.first().id

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(titleBar())
        contentFrame = FrameLayout(this)
        root.addView(contentFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(nav)
        setContentView(root)

        pages = listOf(buildNodesPage(), buildTestPage(), buildHistoryPage(), buildSettingsPage())
        pages.forEach { contentFrame.addView(it) }
        val labels = listOf("节点", "测速", "历史", "设置")
        navButtons = labels.mapIndexed { index, label ->
            Button(this).apply {
                text = label
                textSize = 15f
                setOnClickListener { showPage(index) }
                layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
            }.also { nav.addView(it) }
        }
        showPage(0)
        refreshNodes()
        refreshSubscriptions()
        refreshHistory()
        refreshCurrentNode()

        executor.execute { runCatching { Core.init(this) } }
        if (settings.autoCheckUpdate) {
            executor.execute {
                val info = runCatching { Updater.check(this) }.getOrNull()
                if (info != null) mainHandler.post { showUpdateDialog(info) }
            }
        }
    }

    override fun onDestroy() {
        engine.stop()
        executor.execute { Core.stop() }
        super.onDestroy()
    }

    // ---------- 通用 UI 小工具 ----------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun titleBar(): View = TextView(this).apply {
        text = "小周节点测速"
        textSize = 19f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor("#1565C0"))
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun showPage(index: Int) {
        pages.forEachIndexed { i, page -> page.visibility = if (i == index) View.VISIBLE else View.GONE }
        navButtons.forEachIndexed { i, btn ->
            btn.setTextColor(if (i == index) Color.parseColor("#1565C0") else Color.GRAY)
        }
        if (index == 1) refreshCurrentNode()
        if (index == 2) refreshHistory()
    }

    private fun label(text: String, size: Float = 14f, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.parseColor("#212121"))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(2))
        }

    private fun hint(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.GRAY)
        setPadding(0, dp(2), 0, dp(6))
    }

    private fun button(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 14f
        setOnClickListener { onClick() }
    }

    private fun edit(hintText: String, value: String = "", number: Boolean = false, multi: Boolean = false): EditText =
        EditText(this).apply {
            hint = hintText
            setText(value)
            textSize = 14f
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
            if (multi) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 3
                gravity = Gravity.TOP
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }

    private fun spinner(items: List<String>, selected: Int = 0): Spinner = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(selected.coerceIn(0, items.size - 1))
        layoutParams = LinearLayout.LayoutParams(-1, dp(44))
    }

    private fun row(vararg views: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    private fun pageScroll(content: LinearLayout): ScrollView = ScrollView(this).apply {
        setBackgroundColor(Color.parseColor("#F5F6F8"))
        addView(content.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(24))
        })
    }

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("小周节点测速", text))
        toast("已复制")
    }

    // ---------- 节点页 ----------
    private fun buildNodesPage(): View {
        val content = LinearLayout(this)
        content.addView(label("订阅导入", 16f, true))
        val subNameEdit = edit("订阅名称（如 kexue）")
        val subUrlEdit = edit("订阅链接（https://…）")
        content.addView(subNameEdit)
        content.addView(subUrlEdit)
        content.addView(button("添加订阅并拉取节点") {
            val url = subUrlEdit.text.toString().trim()
            if (url.isBlank()) { toast("先填订阅链接"); return@button }
            val name = subNameEdit.text.toString().trim().ifBlank { "订阅${subscriptions.size + 1}" }
            val sub = Subscription(id = Parsers.newId(), name = name, url = url)
            subscriptions.add(sub)
            store.subscriptions = subscriptions
            refreshSubscriptions()
            fetchSubscription(sub)
        })
        subListLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(subListLayout)

        content.addView(label("粘贴导入", 16f, true))
        content.addView(hint("支持多行节点链接、整段 base64 订阅、Clash YAML、sing-box JSON。UUID/密码只存本机，不显示。"))
        val pasteEdit = edit("把节点链接或订阅文本粘贴到这里", multi = true)
        content.addView(pasteEdit)
        content.addView(button("解析导入") {
            val text = pasteEdit.text.toString()
            if (text.isBlank()) { toast("先粘贴内容"); return@button }
            val result = Parsers.parseAny(text, "手动导入")
            val added = mergeNodes(result.nodes)
            pasteEdit.setText("")
            toast("导入 $added 个节点（${result.format}），重复跳过 ${result.nodes.size - added}，失败 ${result.failed} 行")
            refreshNodes()
        })

        content.addView(label("节点列表", 16f, true))
        nodeCountText = hint("")
        content.addView(nodeCountText)
        searchEdit = edit("搜索名称 / address / SNI")
        content.addView(searchEdit)
        val filterRow = row(
            spinner(listOf("全部协议", "VLESS", "Trojan", "SS", "VMess", "WireGuard", "SOCKS", "HTTP"))
                .also { protocolSpinner = it },
            spinner(listOf("全部传输", "WS", "XHTTP", "gRPC", "TCP", "UDP"))
                .also { networkSpinner = it }
        )
        protocolSpinner.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        networkSpinner.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        content.addView(filterRow)
        sortSpinner = spinner(listOf("按导入顺序", "按上次稳定速度", "按名称"))
        content.addView(sortSpinner)
        content.addView(row(
            button("筛选/排序") { refreshNodes() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            },
            button("全选当前") {
                filteredNodes().forEach { selectedIds.add(it.id) }
                refreshNodes()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) },
            button("清空选择") {
                selectedIds.clear(); refreshNodes()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        ))
        nodeListLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(nodeListLayout)
        content.addView(button("删除全部节点") {
            AlertDialog.Builder(this)
                .setTitle("删除全部节点？")
                .setMessage("节点列表将清空，测速历史不受影响。")
                .setPositiveButton("删除") { _, _ ->
                    nodes.clear(); selectedIds.clear(); currentNodeId = ""
                    store.nodes = nodes; refreshNodes(); refreshCurrentNode()
                }
                .setNegativeButton("取消", null)
                .show()
        })
        return pageScroll(content)
    }

    private fun filteredNodes(): List<Node> {
        val keyword = if (::searchEdit.isInitialized) searchEdit.text.toString().trim().lowercase() else ""
        val protocol = if (::protocolSpinner.isInitialized) protocolSpinner.selectedItemPosition else 0
        val network = if (::networkSpinner.isInitialized) networkSpinner.selectedItemPosition else 0
        val protocols = listOf("", "vless", "trojan", "ss", "vmess", "wireguard", "socks", "http")
        val networks = listOf("", "ws", "xhttp", "grpc", "tcp", "udp")
        var list = nodes.filter { node ->
            (keyword.isBlank() || node.name.lowercase().contains(keyword) ||
                node.address.lowercase().contains(keyword) ||
                node.sni.lowercase().contains(keyword)) &&
                (protocol == 0 || node.protocol == protocols[protocol]) &&
                (network == 0 || node.network == networks[network])
        }
        list = when (if (::sortSpinner.isInitialized) sortSpinner.selectedItemPosition else 0) {
            1 -> list.sortedByDescending { it.lastStableMBps }
            2 -> list.sortedBy { it.name.lowercase() }
            else -> list
        }
        return list
    }

    private fun refreshNodes() {
        if (!::nodeListLayout.isInitialized) return
        val list = filteredNodes()
        nodeCountText.text = "共 ${nodes.size} 个节点，当前显示 ${list.size} 个，已选 ${selectedIds.size} 个。点节点行设为当前测速节点。"
        nodeListLayout.removeAllViews()
        for (node in list) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.WHITE)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, dp(4), 0, dp(4))
                }
                setOnClickListener {
                    currentNodeId = node.id
                    toast("当前节点：${node.title()}")
                    refreshNodes(); refreshCurrentNode()
                }
            }
            val check = CheckBox(this).apply {
                isChecked = selectedIds.contains(node.id)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedIds.add(node.id) else selectedIds.remove(node.id)
                }
            }
            card.addView(check)
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val titlePrefix = if (node.id == currentNodeId) "● " else ""
            texts.addView(label("$titlePrefix${node.title()}", 15f, true))
            texts.addView(hint("${node.endpoint()} · ${node.subtitle()}" +
                (if (node.fragment != null) " · 带分片参数" else "") +
                (if (node.ech.isNotBlank()) " · ECH" else "") +
                (if (node.lastStableMBps >= 0)
                    " · 上次稳定 ${HistoryRecord.fmt(node.lastStableMBps)} MB/s" else "")))
            texts.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            card.addView(texts)
            card.addView(button("测") {
                currentNodeId = node.id
                showPage(1)
                startSingleTest()
            })
            card.addView(button("删") {
                nodes.remove(node)
                selectedIds.remove(node.id)
                store.nodes = nodes
                refreshNodes()
            })
            nodeListLayout.addView(card)
        }
    }

    private fun mergeNodes(newNodes: List<Node>): Int {
        val existing = nodes.map { it.dedupeKey() }.toMutableSet()
        var added = 0
        for (node in newNodes) {
            if (existing.add(node.dedupeKey())) {
                nodes.add(node); added++
            }
        }
        if (currentNodeId.isBlank() && nodes.isNotEmpty()) currentNodeId = nodes.first().id
        store.nodes = nodes
        return added
    }

    private fun refreshSubscriptions() {
        if (!::subListLayout.isInitialized) return
        subListLayout.removeAllViews()
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
        for (sub in subscriptions) {
            val line = row(
                label("${sub.name}（${sub.nodeCount} 个节点" +
                    (if (sub.updatedAt > 0) "，${fmt.format(Date(sub.updatedAt))} 更新" else "") + "）")
                    .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) },
                button("刷新") { fetchSubscription(sub) },
                button("删除") {
                    subscriptions.remove(sub)
                    store.subscriptions = subscriptions
                    refreshSubscriptions()
                }
            )
            subListLayout.addView(line)
        }
    }

    private fun fetchSubscription(sub: Subscription) {
        toast("正在拉取订阅「${sub.name}」…")
        executor.execute {
            try {
                val conn = URL(sub.url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                conn.setRequestProperty("User-Agent", "xiaozhou-speedtest/1.0")
                val text = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                conn.disconnect()
                val result = Parsers.parseAny(text, sub.name)
                mainHandler.post {
                    // 刷新：先移除该订阅旧节点，再导入新节点
                    nodes.removeAll { it.source == sub.name }
                    val added = mergeNodes(result.nodes)
                    sub.updatedAt = System.currentTimeMillis()
                    sub.nodeCount = result.nodes.size
                    store.subscriptions = subscriptions
                    refreshSubscriptions(); refreshNodes(); refreshCurrentNode()
                    toast("订阅「${sub.name}」拉取完成：${result.nodes.size} 个节点，新增 $added")
                }
            } catch (e: Exception) {
                mainHandler.post { toast("订阅拉取失败：${e.message?.take(120)}") }
            }
        }
    }

    // ---------- 测速页 ----------
    private fun buildTestPage(): View {
        val content = LinearLayout(this)
        content.addView(label("当前节点", 16f, true))
        currentNodeText = label("未选择节点", 15f)
        content.addView(currentNodeText)
        content.addView(hint("APP 内嵌 Xray 核心直接连接所选节点测速，不用开 v2rayNG，不开 VPN，不影响其他应用。"))

        content.addView(label("测速源"))
        sourceSpinner = spinner(listOf("Cloudflare", "东京 LibreSpeed", "自定义 URL"), settings.sourceIndex)
        content.addView(sourceSpinner)
        val customUrlEdit = edit("自定义测速文件 URL（https://…）", settings.customUrl)
        content.addView(customUrlEdit)
        customUrlEdit.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                settings.customUrl = customUrlEdit.text.toString().trim()
                store.settings = settings
            }
        }

        content.addView(label("单节点参数（时长秒 / 连接数 / 流量上限 MB）"))
        val paramRow = row(
            edit("时长", settings.durationSec.toString(), number = true).also { durationEdit = it },
            edit("连接数", settings.connections.toString(), number = true).also { connectionsEdit = it },
            edit("上限MB", settings.capMB.toString(), number = true).also { capEdit = it }
        )
        durationEdit.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        connectionsEdit.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        capEdit.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        content.addView(paramRow)

        content.addView(label("TLS 分片"))
        fragmentSpinner = spinner(
            listOf("自动（按订阅 fragment 参数）", "强制开", "强制关"), settings.fragmentMode
        )
        content.addView(fragmentSpinner)
        content.addView(label("ECH"))
        echSpinner = spinner(listOf("按订阅", "强制关"), settings.echMode)
        content.addView(echSpinner)
        compareCheck = CheckBox(this).apply {
            text = "批量测时分片开/关各测一轮对比"
            isChecked = settings.batchFragmentCompare
        }
        content.addView(compareCheck)

        content.addView(button("测当前节点") { startSingleTest() })
        content.addView(row(
            button("批量测选中") { startBatch(selectedOnly = true) }
                .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) },
            button("批量测当前筛选") { startBatch(selectedOnly = false) }
                .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        ))
        content.addView(hint(
            "批量参数：每节点 ${settings.batchDurationSec} 秒 / ${settings.batchConnections} 连接 / " +
                "上限 ${settings.batchCapMB} MB（设置页可改）。开始前会提示预计总流量。"
        ))
        content.addView(button("停止测速") {
            stopRequested = true
            engine.stop()
            phaseText.text = "正在停止 …"
        })

        phaseText = label("就绪", 14f)
        content.addView(phaseText)
        liveText = label("", 20f, true)
        content.addView(liveText)
        curveView = CurveView(this)
        curveView.layoutParams = LinearLayout.LayoutParams(-1, dp(140))
        content.addView(curveView)
        resultText = label("", 14f)
        content.addView(resultText)
        content.addView(button("复制本次结果") {
            if (lastResultCopy.isBlank()) toast("还没有结果") else copyToClipboard(lastResultCopy)
        })
        return pageScroll(content)
    }

    private fun currentNode(): Node? = nodes.firstOrNull { it.id == currentNodeId }

    private fun refreshCurrentNode() {
        if (!::currentNodeText.isInitialized) return
        val node = currentNode()
        currentNodeText.text = if (node == null) "未选择节点（先到节点页导入）"
        else "${node.title()}\n${node.endpoint()} · ${node.subtitle()}"
    }

    private fun readTestParams(batch: Boolean): Triple<Int, Int, Int> {
        settings.sourceIndex = sourceSpinner.selectedItemPosition
        settings.fragmentMode = fragmentSpinner.selectedItemPosition
        settings.echMode = echSpinner.selectedItemPosition
        settings.batchFragmentCompare = compareCheck.isChecked
        store.settings = settings
        return if (batch) {
            Triple(settings.batchDurationSec, settings.batchConnections, settings.batchCapMB)
        } else {
            Triple(
                durationEdit.text.toString().toIntOrNull()?.coerceIn(3, 120) ?: 20,
                connectionsEdit.text.toString().toIntOrNull()?.coerceIn(1, 16) ?: 4,
                capEdit.text.toString().toIntOrNull()?.coerceIn(10, 2000) ?: 200
            )
        }
    }

    private fun startSingleTest() {
        if (testing) { toast("正在测速，先停止"); return }
        val node = currentNode()
        if (node == null) { toast("先导入并选择节点"); return }
        val (duration, connections, cap) = readTestParams(batch = false)
        runQueue(listOf(node), duration, connections, cap, compareFragment = false)
    }

    private fun startBatch(selectedOnly: Boolean) {
        if (testing) { toast("正在测速，先停止"); return }
        val queue = if (selectedOnly) nodes.filter { selectedIds.contains(it.id) }
        else filteredNodes()
        if (queue.isEmpty()) {
            toast(if (selectedOnly) "先在节点页勾选节点" else "当前筛选没有节点")
            return
        }
        val (duration, connections, cap) = readTestParams(batch = true)
        val rounds = if (settings.batchFragmentCompare) 2 else 1
        val estMB = queue.size * cap * rounds
        AlertDialog.Builder(this)
            .setTitle("批量测速确认")
            .setMessage(
                "共 ${queue.size} 个节点${if (rounds == 2) "，分片开/关各一轮" else ""}，" +
                    "每节点上限 $cap MB，预计最多消耗约 $estMB MB 流量。继续？"
            )
            .setPositiveButton("开始") { _, _ ->
                runQueue(queue, duration, connections, cap, settings.batchFragmentCompare)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun runQueue(
        queue: List<Node>, duration: Int, connections: Int, cap: Int, compareFragment: Boolean
    ) {
        testing = true
        stopRequested = false
        val source = Sources.byIndex(settings.sourceIndex, settings.customUrl)
        if (settings.sourceIndex == 2 && settings.customUrl.isBlank()) {
            testing = false
            toast("先填自定义测速 URL")
            return
        }
        resultText.text = ""
        executor.execute {
            runCatching { Core.init(this) }
            val records = mutableListOf<HistoryRecord>()
            val totalRounds = queue.size * if (compareFragment) 2 else 1
            var round = 0
            outer@ for (node in queue) {
                val fragmentModes = if (compareFragment) listOf(true, false)
                else listOf(XrayConfig.fragmentEnabled(node, settings.fragmentMode))
                for (fragmentOn in fragmentModes) {
                    round++
                    val echOn = XrayConfig.echEnabled(node, settings.echMode)
                    mainHandler.post {
                        curveView.points = emptyList()
                        phaseText.text = "第 $round/$totalRounds：${node.title()} ${node.endpoint()}" +
                            "（分片${if (fragmentOn) "开" else "关"}）"
                    }
                    val outcome = engine.runTest(
                        node, source, duration, connections, cap, fragmentOn, echOn,
                        onLive = { live ->
                            mainHandler.post {
                                liveText.text =
                                    "当前 ${HistoryRecord.fmt(live.currentMBps)} MB/s" +
                                        "（${HistoryRecord.fmt(live.currentMBps * 8)} Mbps）" +
                                        "  最大 ${HistoryRecord.fmt(live.maxMBps)} MB/s\n" +
                                        "已下载 ${HistoryRecord.fmt(live.downloadedMB)} MB" +
                                        "  ${HistoryRecord.fmt(live.elapsedSec)} 秒"
                                curveView.points = live.curve
                            }
                        },
                        onPhase = { phase ->
                            mainHandler.post {
                                phaseText.text = "第 $round/$totalRounds：${node.title()} — $phase"
                            }
                        }
                    )
                    val record = HistoryRecord(
                        id = System.currentTimeMillis() + round,
                        time = System.currentTimeMillis(),
                        nodeName = node.title(), address = node.address, port = node.port,
                        protocol = node.protocol, network = node.network, sni = node.sni,
                        fragmentOn = fragmentOn, echOn = echOn,
                        sourceName = source.name, connections = connections,
                        maxMBps = outcome.maxMBps, stableMBps = outcome.stableMBps,
                        avgMBps = outcome.avgMBps, downloadedMB = outcome.downloadedMB,
                        durationSec = outcome.durationSec,
                        latencyMinMs = outcome.latencyMinMs,
                        latencyMedianMs = outcome.latencyMedianMs,
                        exitIp = outcome.exitIp, exitLoc = outcome.exitLoc,
                        exitColo = outcome.exitColo, error = outcome.error
                    )
                    records.add(record)
                    mainHandler.post {
                        history.add(0, record)
                        store.history = history
                        if (outcome.error.isBlank()) {
                            node.lastStableMBps = outcome.stableMBps
                            node.lastTestAt = record.time
                            store.nodes = nodes
                        }
                        lastResultCopy = record.copyText()
                        resultText.text = record.copyText()
                        refreshNodes()
                    }
                    if (engineStopped()) break@outer
                }
            }
            mainHandler.post {
                testing = false
                phaseText.text = "测速完成（${records.size} 条记录）"
                if (records.size > 1) {
                    val ranked = records.filter { it.error.isBlank() }
                        .sortedByDescending { it.stableMBps }
                    val sb = StringBuilder("批量排名（按稳定平均）：\n")
                    ranked.forEachIndexed { i, r ->
                        sb.append("${i + 1}. ${r.nodeName} ${r.address}:${r.port}")
                            .append(" 分片${if (r.fragmentOn) "开" else "关"}")
                            .append(" 稳定 ${HistoryRecord.fmt(r.stableMBps)} MB/s")
                            .append(" 最大 ${HistoryRecord.fmt(r.maxMBps)} MB/s\n")
                    }
                    val failed = records.filter { it.error.isNotBlank() }
                    if (failed.isNotEmpty()) {
                        sb.append("失败 ${failed.size} 个：")
                            .append(failed.joinToString("、") { "${it.nodeName}(${it.error.take(30)})" })
                    }
                    resultText.text = sb.toString()
                    lastResultCopy = sb.toString()
                }
                refreshHistory()
            }
        }
    }

    private fun engineStopped(): Boolean = stopRequested

    @Volatile private var stopRequested = false

    // ---------- 历史页 ----------
    private fun buildHistoryPage(): View {
        val content = LinearLayout(this)
        content.addView(label("按节点对比（每个 address 的最佳稳定速度）", 16f, true))
        compareText = label("", 13f)
        content.addView(compareText)
        content.addView(label("测速历史", 16f, true))
        historyFilterEdit = edit("按 address / 节点名筛选")
        content.addView(historyFilterEdit)
        content.addView(row(
            button("筛选") { refreshHistory() }
                .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) },
            button("清空历史") {
                AlertDialog.Builder(this)
                    .setTitle("清空全部测速历史？")
                    .setPositiveButton("清空") { _, _ ->
                        history.clear(); store.history = history; refreshHistory()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        ))
        historyLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(historyLayout)
        return pageScroll(content)
    }

    private fun refreshHistory() {
        if (!::historyLayout.isInitialized) return
        // 对比汇总
        val byAddress = history.filter { it.error.isBlank() }.groupBy { "${it.address}:${it.port}" }
        compareText.text = if (byAddress.isEmpty()) "暂无成功记录"
        else byAddress.entries.map { (addr, records) ->
            val best = records.maxByOrNull { it.stableMBps }!!
            val latest = records.maxByOrNull { it.time }!!
            "$addr  测${records.size}次  最高稳定 ${HistoryRecord.fmt(best.stableMBps)} MB/s" +
                "  最近 ${HistoryRecord.fmt(latest.stableMBps)} MB/s（${latest.nodeName}）"
        }.joinToString("\n")

        val keyword = historyFilterEdit.text.toString().trim().lowercase()
        val list = history.filter {
            keyword.isBlank() || it.address.lowercase().contains(keyword) ||
                it.nodeName.lowercase().contains(keyword)
        }
        historyLayout.removeAllViews()
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
        for (record in list.take(200)) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.WHITE)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, dp(4), 0, dp(4))
                }
            }
            card.addView(label(
                "${fmt.format(Date(record.time))}  ${record.nodeName}  ${record.address}:${record.port}",
                14f, true
            ))
            card.addView(hint(record.copyText().lines().drop(1).joinToString("\n")))
            card.addView(row(
                button("复制") { copyToClipboard(record.copyText()) },
                button("删除") {
                    history.remove(record); store.history = history; refreshHistory()
                }
            ))
            historyLayout.addView(card)
        }
        if (list.isEmpty()) historyLayout.addView(hint("暂无记录"))
    }

    // ---------- 设置页 ----------
    private fun buildSettingsPage(): View {
        val content = LinearLayout(this)
        content.addView(label("批量测速默认参数", 16f, true))
        content.addView(hint("每节点时长（秒）/ 连接数 / 流量上限（MB），批量测速时使用。"))
        val batchDuration = edit("时长秒", settings.batchDurationSec.toString(), number = true)
        val batchConnections = edit("连接数", settings.batchConnections.toString(), number = true)
        val batchCap = edit("上限MB", settings.batchCapMB.toString(), number = true)
        content.addView(row(batchDuration, batchConnections, batchCap))
        batchDuration.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        batchConnections.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        batchCap.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        content.addView(button("保存批量参数") {
            settings.batchDurationSec = batchDuration.text.toString().toIntOrNull()?.coerceIn(3, 120) ?: 10
            settings.batchConnections = batchConnections.text.toString().toIntOrNull()?.coerceIn(1, 16) ?: 4
            settings.batchCapMB = batchCap.text.toString().toIntOrNull()?.coerceIn(10, 2000) ?: 50
            store.settings = settings
            toast("已保存")
        })

        content.addView(label("更新", 16f, true))
        val autoUpdateSwitch = Switch(this).apply {
            text = "启动时自动检查更新"
            isChecked = settings.autoCheckUpdate
            setOnCheckedChangeListener { _, checked ->
                settings.autoCheckUpdate = checked
                store.settings = settings
            }
        }
        content.addView(autoUpdateSwitch)
        content.addView(button("立即检查更新") {
            toast("正在检查更新 …")
            executor.execute {
                val info = runCatching { Updater.check(this) }.getOrNull()
                mainHandler.post {
                    if (info == null) toast("已是最新版 v${Updater.currentVersion(this)}")
                    else showUpdateDialog(info)
                }
            }
        })

        content.addView(label("关于", 16f, true))
        content.addView(hint(
            "小周节点测速 v${Updater.currentVersion(this)}（xiaozhou 出品）\n" +
                "内嵌 Xray 核心（AndroidLibXrayLite），只开本地代理给自己测速，" +
                "不开 VPN、不影响其他应用。\n" +
                "节点凭据只存本机私有存储，不上传、不显示明文。\n" +
                "出口 IP 是流量出节点后的地址，不等于 address 入口 IP。"
        ))
        val coreVersionText = hint("核心版本：查询中 …")
        content.addView(coreVersionText)
        executor.execute {
            runCatching { Core.init(this) }
            val v = Core.version()
            mainHandler.post { coreVersionText.text = "核心版本：$v" }
        }
        return pageScroll(content)
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        AlertDialog.Builder(this)
            .setTitle("发现新版 v${info.version}")
            .setMessage(
                "当前 v${Updater.currentVersion(this)}，新版 v${info.version}" +
                    (if (info.apkSize > 0) "（${info.apkSize / 1048576} MB）" else "") +
                    "\n\n${info.notes.take(800)}"
            )
            .setPositiveButton("下载并安装") { _, _ -> downloadAndInstall(info) }
            .setNegativeButton("以后再说", null)
            .show()
    }

    private fun downloadAndInstall(info: UpdateInfo) {
        if (!Updater.canInstall(this)) {
            AlertDialog.Builder(this)
                .setTitle("需要允许安装未知应用")
                .setMessage("请在系统设置里允许「小周节点测速」安装应用，然后回来重新点检查更新。")
                .setPositiveButton("去设置") { _, _ -> Updater.requestInstallPermission(this) }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        toast("正在下载更新 …")
        executor.execute {
            try {
                val file = Updater.downloadApk(this, info) { percent ->
                    mainHandler.post { phaseText.text = "下载更新 $percent%" }
                }
                mainHandler.post {
                    toast("下载完成，调起安装")
                    runCatching { Updater.installApk(this, file) }
                        .onFailure { toast("调起安装失败：${it.message?.take(100)}") }
                }
            } catch (e: Exception) {
                mainHandler.post { toast("下载更新失败：${e.message?.take(120)}") }
            }
        }
    }
}

/** 速度曲线 */
class CurveView(context: Context) : View(context) {
    var points: List<Double> = emptyList()
        set(value) {
            field = value
            invalidate()
        }
    private val linePaint = Paint().apply {
        color = Color.parseColor("#1565C0")
        strokeWidth = 4f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }
    private val fillPaint = Paint().apply {
        color = Color.parseColor("#331565C0")
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        if (points.size < 2) return
        val maxValue = (points.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        val stepX = width.toFloat() / (points.size - 1).coerceAtLeast(1)
        val path = android.graphics.Path()
        points.forEachIndexed { i, v ->
            val x = i * stepX
            val y = height - (v / maxValue).toFloat() * (height - 16) - 8
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val fillPath = android.graphics.Path(path)
        fillPath.lineTo(width.toFloat(), height.toFloat())
        fillPath.lineTo(0f, height.toFloat())
        fillPath.close()
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(path, linePaint)
    }
}
