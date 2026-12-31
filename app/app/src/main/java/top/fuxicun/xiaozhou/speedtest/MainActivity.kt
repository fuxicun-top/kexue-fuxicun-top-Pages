package top.fuxicun.xiaozhou.speedtest

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.TranslateAnimation
import android.view.animation.AnimationSet
import android.view.animation.DecelerateInterpolator
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 主界面（Material 3，参考 v2rayNG/Hiddify/NekoBox 的页面结构与设计语言，
 * 代码与视觉均为自行实现）：底部导航 节点/测速/历史/设置。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var store: Store
    private var nodes: MutableList<Node> = mutableListOf()
    private var subscriptions: MutableList<Subscription> = mutableListOf()
    private var history: MutableList<HistoryRecord> = mutableListOf()
    private lateinit var settings: AppSettings

    private val selectedIds = mutableSetOf<String>()
    private var currentNodeId: String = ""
    private val engine = Engine()
    private val connectivity = ConnectivityTester()
    @Volatile private var testing = false
    @Volatile private var pinging = false
    @Volatile private var stopRequested = false
    private val testExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val livePending = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null

    private lateinit var contentFrame: FrameLayout
    private lateinit var pages: List<View>
    private lateinit var bottomNav: BottomNavigationView

    // 节点页
    private lateinit var nodeListLayout: LinearLayout
    private lateinit var searchEdit: EditText
    private lateinit var protocolSpinner: Spinner
    private lateinit var networkSpinner: Spinner
    private lateinit var sortSpinner: Spinner
    private lateinit var subListLayout: LinearLayout
    private lateinit var nodeCountText: TextView
    private lateinit var pingProgress: LinearProgressIndicator
    private lateinit var pingStatusText: TextView
    private lateinit var pingStopButton: MaterialButton
    private var onlyOkFilter = false
    // 节点卡片徽章注册表：状态变化只原地更新对应卡片，不整表重建
    private class CardRefs(val badge: TextView, val spinner: ProgressBar)
    private val cardRefs = mutableMapOf<String, CardRefs>()
    private val fetchingSubs = mutableSetOf<String>()
    private val subStatusRefs = mutableMapOf<String, TextView>()

    // 测速页
    private lateinit var currentNodeText: TextView
    private lateinit var phaseText: TextView
    private lateinit var bigSpeedText: TextView
    private lateinit var liveDetailText: TextView
    private lateinit var resultText: TextView
    private lateinit var curveView: CurveView
    private lateinit var testProgress: LinearProgressIndicator
    private lateinit var sourceSpinner: Spinner
    private lateinit var durationEdit: EditText
    private lateinit var connectionsEdit: EditText
    private lateinit var capEdit: EditText
    private lateinit var fragmentSpinner: Spinner
    private lateinit var echSpinner: Spinner
    private lateinit var compareCheck: MaterialCheckBox
    private var lastResultCopy: String = ""

    // 历史页
    private lateinit var historyLayout: LinearLayout
    private lateinit var historyFilterEdit: TextInputEditText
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
        requestNotificationPermission()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(headerBar())
        contentFrame = FrameLayout(this)
        root.addView(contentFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        bottomNav = BottomNavigationView(this).apply {
            inflateMenu(R.menu.bottom_nav)
            labelVisibilityMode =
                com.google.android.material.navigation.NavigationBarView.LABEL_VISIBILITY_LABELED
            setBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
            elevation = dp(8).toFloat()
            setOnItemSelectedListener { item ->
                showPage(
                    when (item.itemId) {
                        R.id.nav_test -> 1
                        R.id.nav_history -> 2
                        R.id.nav_settings -> 3
                        else -> 0
                    }
                )
                true
            }
        }
        root.addView(bottomNav)
        setContentView(root)

        pages = listOf(buildNodesPage(), buildTestPage(), buildHistoryPage(), buildSettingsPage())
        pages.forEach { contentFrame.addView(it) }
        showPage(0)
        refreshNodes()
        refreshSubscriptions()
        refreshHistory()
        refreshCurrentNode()
        if (AppLog.hasCrash()) {
            toast("检测到上次崩溃日志，可在设置页查看复制")
        }

        ioExecutor.execute { runCatching { Core.init(this) } }
        if (settings.autoCheckUpdate) {
            ioExecutor.execute {
                // 启动自动检查：失败静默（只记日志），有新版才弹窗
                val result = runCatching { Updater.check(this) }.getOrNull()
                if (result is UpdateCheckResult.Available) {
                    mainHandler.post { showUpdateDialog(result.info) }
                }
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stopRequested = true
        engine.stop()
        connectivity.stop()
        TestService.stop(this)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                requestPermissions(
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001
                )
            }
        }
    }

    private fun acquireWakeLock() {
        releaseWakeLock()
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "xiaozhou:speedtest"
            ).apply { acquire(30 * 60 * 1000L) }
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    // ---------- 通用 UI 小工具 ----------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun color(attr: Int): Int = MaterialColors.getColor(this, attr, Color.GRAY)

    private fun headerBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(10))
        }
        bar.addView(TextView(this).apply {
            text = "小周节点测速"
            textSize = 22f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        bar.addView(TextView(this).apply {
            text = "v${Updater.currentVersion(this@MainActivity)}"
            textSize = 13f
            setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
        })
        return bar
    }

    private fun showPage(index: Int) {
        pages.forEachIndexed { i, page ->
            val show = i == index
            if (show && page.visibility != View.VISIBLE) {
                page.visibility = View.VISIBLE
                page.startAnimation(AnimationSet(true).apply {
                    addAnimation(AlphaAnimation(0f, 1f))
                    addAnimation(TranslateAnimation(0f, 0f, dp(14).toFloat(), 0f))
                    duration = 220
                    interpolator = DecelerateInterpolator()
                })
            } else if (!show) {
                page.visibility = View.GONE
            }
        }
        if (index == 1) refreshCurrentNode()
        if (index == 2) refreshHistory()
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 17f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
        setPadding(dp(4), dp(18), dp(4), dp(8))
    }

    private fun bodyText(text: String, size: Float = 14f): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }

    private fun hint(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
        setPadding(dp(4), dp(2), dp(4), dp(8))
    }

    private fun MaterialButton.noClip() {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        insetTop = 0
        insetBottom = 0
        minHeight = dp(48)
        // 横向内边距收窄，长文案按钮不再被截断
        setPadding(dp(8), dp(10), dp(8), dp(10))
    }

    private fun primaryButton(text: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this).apply {
            this.text = text
            textSize = 15f
            cornerRadius = dp(14)
            noClip()
            minHeight = dp(54)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(4), dp(6), dp(4), dp(6))
            }
            setOnClickListener { onClick() }
        }

    private fun tonalButton(text: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this).apply {
            this.text = text
            textSize = 14f
            cornerRadius = dp(14)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                color(com.google.android.material.R.attr.colorSecondaryContainer)
            )
            setTextColor(color(com.google.android.material.R.attr.colorOnSecondaryContainer))
            noClip()
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(4), dp(6), dp(4), dp(6))
            }
            setOnClickListener { onClick() }
        }

    /** 次要操作：outlined 容器按钮，可点区域一目了然（不再用纯文字按钮） */
    private fun textButton(
        text: String, danger: Boolean = false, onClick: () -> Unit
    ): MaterialButton =
        MaterialButton(
            this, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            this.text = text
            textSize = 14f
            cornerRadius = dp(12)
            noClip()
            minHeight = dp(48)
            if (danger) {
                val red = color(com.google.android.material.R.attr.colorError)
                setTextColor(red)
                strokeColor = android.content.res.ColorStateList.valueOf(red)
            }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(4), dp(6), dp(4), dp(6))
            }
            setOnClickListener { onClick() }
        }

    private fun input(
        hintText: String, value: String = "", number: Boolean = false,
        multi: Boolean = false
    ): Pair<TextInputLayout, TextInputEditText> {
        val edit = TextInputEditText(this).apply {
            setText(value)
            textSize = 15f
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
            if (multi) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 3
                gravity = Gravity.TOP
            }
        }
        // 用 OutlinedBox 样式资源包装上下文，确保四边描边盒子真渲染
        // （此前传 defStyleAttr 在真机上只显示下划线）
        val layout = TextInputLayout(
            android.view.ContextThemeWrapper(
                this,
                com.google.android.material.R.style.Widget_Material3_TextInputLayout_OutlinedBox
            )
        ).apply {
            hint = hintText
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            boxBackgroundColor = color(com.google.android.material.R.attr.colorSurface)
            // 强制四边描边可见，避免只剩一条下划线看不出是输入框
            boxStrokeWidth = dp(1)
            boxStrokeWidthFocused = dp(2)
            setBoxStrokeColorStateList(
                android.content.res.ColorStateList.valueOf(
                    color(com.google.android.material.R.attr.colorOutline)
                )
            )
            setBoxCornerRadii(dp(14).toFloat(), dp(14).toFloat(), dp(14).toFloat(), dp(14).toFloat())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(4), dp(6), dp(4), dp(6))
            }
            addView(edit)
        }
        return layout to edit
    }

    /**
     * 参数小输入框：标签在框上方完整显示（不截断），输入框自绘 outlined 盒子。
     * 三个并排一行等分（时长/连接数/流量上限），不再两行排布。
     */
    private fun paramInput(label: String, value: String): Pair<View, EditText> {
        val edit = EditText(this).apply {
            setText(value)
            textSize = 16f
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_NUMBER
            minHeight = dp(52)
            setPadding(dp(6), dp(10), dp(6), dp(10))
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(color(com.google.android.material.R.attr.colorSurface))
                setStroke(dp(1), color(com.google.android.material.R.attr.colorOutline))
            }
            setOnFocusChangeListener { _, hasFocus ->
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(color(com.google.android.material.R.attr.colorSurface))
                    setStroke(
                        dp(if (hasFocus) 2 else 1),
                        color(
                            if (hasFocus) com.google.android.material.R.attr.colorPrimary
                            else com.google.android.material.R.attr.colorOutline
                        )
                    )
                }
            }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(4), dp(6), dp(4), dp(6))
            }
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 12.5f
                maxLines = 1
                gravity = Gravity.CENTER
                setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
                setPadding(0, 0, 0, dp(4))
            })
            addView(edit)
        }
        return column to edit
    }

    /** 下拉框：outlined 盒子（边框+容器底色+箭头），明确可点区域 */
    private fun spinner(items: List<String>, selected: Int = 0): Spinner = Spinner(this).apply {
        adapter = object : ArrayAdapter<String>(
            this@MainActivity, android.R.layout.simple_spinner_item, items
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.textSize = 15f
                v.maxLines = 1
                v.ellipsize = android.text.TextUtils.TruncateAt.END
                v.setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
                v.setPadding(dp(10), dp(12), dp(30), dp(12))
                return v
            }
            override fun getDropDownView(
                position: Int, convertView: View?, parent: ViewGroup
            ): View {
                val v = super.getDropDownView(position, convertView, parent) as TextView
                v.textSize = 15f
                v.setPadding(dp(16), dp(14), dp(16), dp(14))
                return v
            }
        }.apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        setSelection(selected.coerceIn(0, items.size - 1))
        // outlined 盒子 + 右侧可见下拉箭头，一眼看出可点开选择
        val box = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(color(com.google.android.material.R.attr.colorSurface))
            setStroke(dp(1), color(com.google.android.material.R.attr.colorOutline))
        }
        val arrow = getDrawable(R.drawable.ic_spinner_arrow)
        background = if (arrow != null) {
            LayerDrawable(arrayOf(box, arrow)).apply {
                setLayerGravity(1, Gravity.END or Gravity.CENTER_VERTICAL)
                setLayerWidth(1, dp(28))
                setLayerHeight(1, dp(28))
                setLayerInsetEnd(1, dp(10))
            }
        } else box
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6))
        }
        minimumHeight = dp(52)
    }

    private fun row(vararg views: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    private fun card(content: View): MaterialCardView = MaterialCardView(this).apply {
        radius = dp(18).toFloat()
        cardElevation = dp(1).toFloat()
        strokeWidth = dp(1)
        strokeColor = color(com.google.android.material.R.attr.colorOutline)
        setCardBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6))
        }
        addView(content)
    }

    private fun pageScroll(content: LinearLayout): ScrollView = ScrollView(this).apply {
        isFillViewport = true
        addView(content.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(28))
        })
    }

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("小周节点测速", text))
        toast("已复制")
    }

    private fun chip(text: String): Chip = Chip(this).apply {
        this.text = text
        textSize = 12f
        isClickable = false
        isCheckable = false
        chipMinHeight = dp(32).toFloat()
        setEnsureMinTouchTargetSize(false)
    }

    /** 徽章实时状态机：未测→排队中→测试中(转圈)→通(延迟)/不通(原因)；测速中显示实时速度 */
    private fun applyBadge(node: Node, badge: TextView, spinner: ProgressBar?) {
        val ms = if (node.httpPingMs > 0) node.httpPingMs else node.tcpPingMs
        val grade = ConnectivityLogic.grade(node.pingStatus, ms)
        val (bg, fg, label, spinning) = when (node.liveState) {
            1 -> listOf("#8D6E00", "#FFFFFF", "排队中", "1")
            2 -> listOf("#1565C0", "#FFFFFF", "测试中", "1")
            3 -> listOf("#1565C0", "#FFFFFF",
                "测速中 ${HistoryRecord.fmt(node.liveSpeedMBps)} MB/s", "1")
            4 -> listOf("#1B7A43", "#FFFFFF",
                "✓ ${HistoryRecord.fmt(node.lastStableMBps)} MB/s", "0")
            5 -> listOf("#C62828", "#FFFFFF",
                "失败" + if (node.liveNote.isNotBlank()) "·${node.liveNote.take(10)}" else "", "0")
            else -> when (grade) {
                1, 2, 3, 4 -> {
                    val colors = listOf("#1B7A43", "#7CB342", "#F9A825", "#EF6C00")
                    // TCP 通但真连接失败：明示部分通，不冒充全通（橙色）
                    if (node.httpPingMs <= 0 && node.tcpPingMs > 0 &&
                        node.pingFailReason.isNotBlank()
                    ) {
                        listOf("#EF6C00", "#FFFFFF", "TCP ${ms}ms·真连接失败", "0")
                    } else {
                        val label = if (node.httpPingMs > 0) "${ms}ms" else "TCP ${ms}ms"
                        listOf(colors[grade - 1], if (grade == 3) "#212121" else "#FFFFFF", label, "0")
                    }
                }
                5 -> listOf("#C62828", "#FFFFFF",
                    "不通" + if (node.pingFailReason.isNotBlank())
                        "·${node.pingFailReason.take(8)}" else "", "0")
                else -> listOf("#9E9E9E", "#FFFFFF", "未测", "0")
            }
        }
        badge.text = label
        badge.setTextColor(Color.parseColor(fg))
        badge.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor(bg))
        }
        spinner?.visibility = if (spinning == "1") View.VISIBLE else View.GONE
    }

    private fun pingBadge(node: Node): TextView = TextView(this).apply {
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(10), dp(3), dp(10), dp(3))
    }

    /** 原地更新单个节点徽章（主线程调用），带轻微淡入动画，不重建列表 */
    private fun updateNodeBadge(node: Node) {
        val refs = cardRefs[node.id] ?: return
        applyBadge(node, refs.badge, refs.spinner)
        refs.badge.alpha = 0.55f
        refs.badge.animate().alpha(1f).setDuration(180).start()
    }

    // ---------- 节点页 ----------
    /** 节点页顶部固定操作栏：不随列表滚动消失，连通性测试入口一眼可见 */
    private fun connectivityBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
            elevation = dp(1).toFloat()
        }
        bar.addView(row(
            primaryButton("批量测试连接") { startConnectivity(selectedOnly = false) }
                .apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1.4f).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                    minHeight = dp(50)
                },
            tonalButton("测选中") { startConnectivity(selectedOnly = true) }
                .apply { minHeight = dp(50) },
            textButton("停止") {
                connectivity.stop()
                pingStatusText.text = "正在停止 …"
            }.also { pingStopButton = it }
                .apply {
                    minHeight = dp(50)
                    isEnabled = false
                    alpha = 0.45f
                }
        ))
        pingProgress = LinearProgressIndicator(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(4), dp(4), dp(4), dp(2))
            }
        }
        bar.addView(pingProgress)
        pingStatusText = hint("先测连接再测速度：批量测试当前筛选的全部节点，通的标延迟、不通标红。")
            .apply { setPadding(dp(6), dp(2), dp(6), dp(2)) }
        bar.addView(pingStatusText)
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        quickRow.addView(Chip(this).apply {
            text = "只看通的"
            isCheckable = true
            chipMinHeight = dp(48).toFloat()
            setOnCheckedChangeListener { _, checked ->
                onlyOkFilter = checked
                refreshNodes()
            }
        })
        quickRow.addView(tonalButton("选中全部通的") {
            val ok = ConnectivityLogic.onlyOk(filteredNodes())
            ok.forEach { selectedIds.add(it.id) }
            toast("已选中 ${ok.size} 个连通节点")
            refreshNodes()
        }.apply { minHeight = dp(48) })
        quickRow.addView(tonalButton("按延迟排序") {
            if (::sortSpinner.isInitialized) sortSpinner.setSelection(1)
            refreshNodes()
            toast("已按真连接延迟排序")
        }.apply { minHeight = dp(48) })
        bar.addView(quickRow)
        return bar
    }

    private fun buildNodesPage(): View {
        val content = LinearLayout(this)
        content.addView(sectionTitle("订阅导入"))
        val (subNameLayout, subNameEdit) = input("订阅名称（如 kexue）")
        val (subUrlLayout, subUrlEdit) = input("订阅链接（https://…）")
        content.addView(subNameLayout)
        content.addView(subUrlLayout)
        content.addView(primaryButton("添加订阅并拉取节点") {
            val url = subUrlEdit.text.toString().trim()
            if (url.isBlank()) { toast("先填订阅链接"); return@primaryButton }
            if (!url.startsWith("https://") && !url.startsWith("http://")) {
                toast("订阅链接要以 https:// 开头"); return@primaryButton
            }
            val name = subNameEdit.text.toString().trim()
                .ifBlank { "订阅${subscriptions.size + 1}" }
            val sub = Subscription(id = Parsers.newId(), name = name, url = url)
            subscriptions.add(sub)
            store.subscriptions = subscriptions
            refreshSubscriptions()
            fetchSubscription(sub)
        })
        subListLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(subListLayout)

        content.addView(sectionTitle("粘贴导入"))
        content.addView(hint("支持多行节点链接、整段 base64 订阅、Clash YAML、sing-box JSON。UUID/密码只存本机，不显示。"))
        val (pasteLayout, pasteEdit) = input("把节点链接或订阅文本粘贴到这里", multi = true)
        content.addView(pasteLayout)
        content.addView(tonalButton("解析导入") {
            val text = pasteEdit.text.toString()
            if (text.isBlank()) { toast("先粘贴内容"); return@tonalButton }
            val result = Parsers.parseAny(text, "手动导入")
            val added = mergeNodes(result.nodes)
            pasteEdit.setText("")
            if (result.nodes.isEmpty()) {
                toast("没解析到节点，检查粘贴内容是不是节点链接或订阅文本")
            } else {
                toast("导入 $added 个节点（${result.format}），重复跳过 ${result.nodes.size - added}，失败 ${result.failed} 行")
            }
            refreshNodes()
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6)) } })

        content.addView(sectionTitle("节点列表"))
        nodeCountText = hint("")
        content.addView(nodeCountText)

        // 搜索一行（搜索框+全选+清空），筛选一行（协议/传输/排序三等分），选中即时生效
        val searchBox = EditText(this).apply {
            hint = "搜索名称 / address / SNI"
            textSize = 15f
            maxLines = 1
            minHeight = dp(52)
            setPadding(dp(14), dp(10), dp(10), dp(10))
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            setHintTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(color(com.google.android.material.R.attr.colorSurface))
                setStroke(dp(1), color(com.google.android.material.R.attr.colorOutline))
            }
            val icon = getDrawable(R.drawable.ic_search)
            if (icon != null) {
                icon.setBounds(0, 0, dp(20), dp(20))
                setCompoundDrawables(icon, null, null, null)
                compoundDrawablePadding = dp(8)
            }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1.6f).apply {
                setMargins(dp(4), dp(6), dp(4), dp(6))
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {
                    refreshNodes()
                }
                override fun afterTextChanged(e: Editable?) {}
            })
        }
        searchEdit = searchBox
        content.addView(row(
            searchBox,
            tonalButton("全选当前") {
                filteredNodes().forEach { selectedIds.add(it.id) }
                refreshNodes()
            }.apply { minHeight = dp(52) },
            tonalButton("清空选择") {
                selectedIds.clear(); refreshNodes()
            }.apply { minHeight = dp(52) }
        ))
        val filterRow = row(
            spinner(listOf("协议·全部", "VLESS", "Trojan", "SS", "VMess", "WireGuard", "SOCKS", "HTTP"))
                .also { protocolSpinner = it },
            spinner(listOf("传输·全部", "WS", "XHTTP", "gRPC", "TCP", "UDP"))
                .also { networkSpinner = it },
            spinner(listOf("排序·导入", "排序·延迟", "排序·速度", "排序·名称"))
                .also { sortSpinner = it }
        )
        listOf(protocolSpinner, networkSpinner, sortSpinner).forEach { sp ->
            sp.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(4), dp(6), dp(4), dp(6))
            }
            sp.minimumHeight = dp(52)
            // 下拉选中即时筛选，不再需要「应用筛选」按钮
            sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?, view: View?, position: Int, id: Long
                ) { refreshNodes() }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        content.addView(filterRow)
        nodeListLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(nodeListLayout)
        content.addView(textButton("删除全部节点", danger = true) {
            MaterialAlertDialogBuilder(this)
                .setTitle("删除全部节点？")
                .setMessage("节点列表将清空，测速历史不受影响。")
                .setPositiveButton("删除") { _, _ ->
                    nodes.clear(); selectedIds.clear(); currentNodeId = ""
                    store.nodes = nodes; refreshNodes(); refreshCurrentNode()
                }
                .setNegativeButton("取消", null)
                .show()
        })
        // 固定操作栏在上、内容滚动在下：滑到节点列表时连通性入口始终可见
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(connectivityBar())
            addView(pageScroll(content), LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun filteredNodes(): List<Node> {
        val keyword = if (::searchEdit.isInitialized)
            searchEdit.text.toString().trim().lowercase() else ""
        val protocol = if (::protocolSpinner.isInitialized)
            protocolSpinner.selectedItemPosition else 0
        val network = if (::networkSpinner.isInitialized)
            networkSpinner.selectedItemPosition else 0
        val protocols = listOf("", "vless", "trojan", "ss", "vmess", "wireguard", "socks", "http")
        val networks = listOf("", "ws", "xhttp", "grpc", "tcp", "udp")
        var list = nodes.filter { node ->
            (keyword.isBlank() || node.name.lowercase().contains(keyword) ||
                node.address.lowercase().contains(keyword) ||
                node.sni.lowercase().contains(keyword)) &&
                (protocol == 0 || node.protocol == protocols[protocol]) &&
                (network == 0 || node.network == networks[network]) &&
                (!onlyOkFilter || node.pingStatus == PingStatus.OK)
        }
        list = when (if (::sortSpinner.isInitialized) sortSpinner.selectedItemPosition else 0) {
            1 -> ConnectivityLogic.sortByPing(list)
            2 -> list.sortedByDescending { it.lastStableMBps }
            3 -> list.sortedBy { it.name.lowercase() }
            else -> list
        }
        return list
    }

    private fun nodeCountSummary(shown: Int): String {
        val okCount = nodes.count { it.pingStatus == PingStatus.OK }
        val failCount = nodes.count { it.pingStatus == PingStatus.FAIL }
        return "共 ${nodes.size} 个节点，显示 $shown 个，已选 ${selectedIds.size} 个" +
            "｜连通 $okCount · 不通 $failCount · 未测 ${nodes.size - okCount - failCount}" +
            "\n点节点卡片设为当前测速节点。"
    }

    private fun refreshNodes() {
        if (!::nodeListLayout.isInitialized) return
        val list = filteredNodes()
        nodeCountText.text = nodeCountSummary(list.size)
        cardRefs.clear()
        nodeListLayout.removeAllViews()
        if (list.isEmpty()) {
            nodeListLayout.addView(card(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(20), dp(28), dp(20), dp(28))
                addView(bodyText(
                    if (nodes.isEmpty()) "暂无节点" else "筛选无结果", 17f
                ).apply {
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    gravity = Gravity.CENTER
                })
                addView(hint(
                    if (nodes.isEmpty()) "在上方添加订阅链接或粘贴节点链接导入"
                    else "当前筛选/搜索没有节点，清空搜索或改筛选条件"
                ).apply {
                    gravity = Gravity.CENTER
                })
            }))
            return
        }
        for ((index, node) in list.withIndex()) {
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(12))
            }
            // 标题行：复选框 + 名称（最多两行完整显示）+ 延迟徽章
            val check = MaterialCheckBox(this).apply {
                isChecked = selectedIds.contains(node.id)
                contentDescription = "选择节点 ${node.title()}"
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedIds.add(node.id) else selectedIds.remove(node.id)
                    nodeCountText.text = nodeCountSummary(list.size)
                }
            }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(check)
            titleRow.addView(bodyText(node.title(), 16.5f).apply {
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(2), dp(2), dp(8), dp(2))
            })
            val badgeSpinner = ProgressBar(this).apply {
                isIndeterminate = true
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                    setMargins(dp(4), 0, dp(6), 0)
                }
            }
            val badge = pingBadge(node)
            applyBadge(node, badge, badgeSpinner)
            cardRefs[node.id] = CardRefs(badge, badgeSpinner)
            titleRow.addView(badgeSpinner)
            titleRow.addView(badge)
            inner.addView(titleRow)
            // address:端口 等宽单行，中间省略不拆端口
            inner.addView(hint(node.endpoint()).apply {
                typeface = Typeface.MONOSPACE
                textSize = 13.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setPadding(dp(52), 0, dp(4), dp(6))
            })
            // 标签流式换行，完整显示
            val tags = ChipGroup(this).apply {
                isSingleLine = false
                chipSpacingHorizontal = dp(6)
                chipSpacingVertical = dp(4)
                setPadding(dp(48), 0, 0, dp(4))
            }
            if (node.id == currentNodeId) tags.addView(chip("● 当前节点"))
            tags.addView(chip(node.protocol.uppercase() +
                if (node.network.isNotBlank() && node.protocol != "wireguard")
                    " · ${node.network.uppercase()}" else ""))
            if (node.sni.isNotBlank()) tags.addView(chip("SNI ${node.sni}"))
            if (node.fragment != null) tags.addView(chip("分片"))
            if (node.ech.isNotBlank()) tags.addView(chip("ECH"))
            if (node.lastStableMBps >= 0) {
                tags.addView(chip("稳定 ${HistoryRecord.fmt(node.lastStableMBps)} MB/s"))
            }
            inner.addView(tags)
            // 操作行：底部三按钮等分（测连接/测速/删除），不再挤占信息区
            inner.addView(row(
                tonalButton("测连接") { startSingleConnectivity(node) },
                tonalButton("测速") {
                    currentNodeId = node.id
                    bottomNav.selectedItemId = R.id.nav_test
                    showPage(1)
                    startSingleTest()
                },
                textButton("删除", danger = true) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("删除节点？")
                        .setMessage("「${node.title()}」将从列表移除，测速历史不受影响。")
                        .setPositiveButton("删除") { _, _ ->
                            nodes.remove(node)
                            selectedIds.remove(node.id)
                            if (currentNodeId == node.id) {
                                currentNodeId = nodes.firstOrNull()?.id ?: ""
                            }
                            store.nodes = nodes
                            refreshNodes(); refreshCurrentNode()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            ))
            val nodeCard = card(inner)
            if (node.id == currentNodeId) {
                nodeCard.strokeColor =
                    color(com.google.android.material.R.attr.colorPrimary)
                nodeCard.strokeWidth = dp(2)
            }
            nodeCard.isClickable = true
            nodeCard.setOnClickListener {
                currentNodeId = node.id
                toast("当前节点：${node.title()}")
                refreshNodes(); refreshCurrentNode()
            }
            if (index < 12) {
                nodeCard.alpha = 0f
                nodeCard.animate().alpha(1f).setDuration(240)
                    .setStartDelay((index * 28).toLong()).start()
            }
            nodeListLayout.addView(nodeCard)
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
        subStatusRefs.clear()
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
        for (sub in subscriptions) {
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(10))
            }
            inner.addView(bodyText(sub.name, 16f).apply {
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val statusView = hint(
                (if (fetchingSubs.contains(sub.id)) "拉取中 … · " else "") +
                "${sub.nodeCount} 个节点" +
                    (if (sub.dupCount > 0)
                        "（订阅共 ${sub.nodeCount + sub.dupCount} 条，${sub.dupCount} 条重复已合并）"
                    else "") +
                    (if (sub.updatedAt > 0) " · ${fmt.format(Date(sub.updatedAt))} 更新" else "")
            )
            subStatusRefs[sub.id] = statusView
            inner.addView(statusView)
            inner.addView(row(
                tonalButton("刷新订阅") { fetchSubscription(sub) },
                textButton("删除订阅", danger = true) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("删除订阅？")
                        .setMessage("「${sub.name}」订阅记录将删除，已导入的节点保留在列表里。")
                        .setPositiveButton("删除") { _, _ ->
                            subscriptions.remove(sub)
                            store.subscriptions = subscriptions
                            refreshSubscriptions()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            ))
            subListLayout.addView(card(inner))
        }
    }

    private fun fetchSubscription(sub: Subscription) {
        if (fetchingSubs.contains(sub.id)) { toast("订阅「${sub.name}」正在拉取"); return }
        fetchingSubs.add(sub.id)
        subStatusRefs[sub.id]?.text = "拉取中 …（当前 ${sub.nodeCount} 个节点）"
        toast("正在拉取订阅「${sub.name}」…")
        ioExecutor.execute {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(sub.url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", "xiaozhou-speedtest/1.0")
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("服务器返回 HTTP ${conn.responseCode}")
                }
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.size > 5 * 1024 * 1024) {
                    throw IllegalStateException("订阅内容过大（超过 5MB），已停止导入")
                }
                val text = String(bytes, Charsets.UTF_8)
                val result = Parsers.parseAny(text, sub.name)
                if (result.nodes.isEmpty()) {
                    throw IllegalStateException("订阅里没解析到节点，旧节点已保留")
                }
                mainHandler.post {
                    fetchingSubs.remove(sub.id)
                    nodes.removeAll { it.source == sub.name }
                    val added = mergeNodes(result.nodes)
                    sub.updatedAt = System.currentTimeMillis()
                    // 订阅条数与列表实际节点数对齐明示：重复条目合并数单独记录
                    sub.nodeCount = nodes.count { it.source == sub.name }
                    sub.dupCount = (result.nodes.size - sub.nodeCount).coerceAtLeast(0)
                    store.subscriptions = subscriptions
                    // 清理失效选中与当前节点（刷新后节点 id 会变）
                    val validIds = nodes.map { it.id }.toSet()
                    selectedIds.retainAll(validIds)
                    if (currentNodeId !in validIds) {
                        currentNodeId = nodes.firstOrNull()?.id ?: ""
                    }
                    refreshSubscriptions(); refreshNodes(); refreshCurrentNode()
                    toast("订阅「${sub.name}」拉取完成：共 ${result.nodes.size} 条，实际 ${sub.nodeCount} 个节点" +
                        (if (sub.dupCount > 0) "，${sub.dupCount} 条重复已合并" else "") +
                        (if (result.failed > 0) "，${result.failed} 条解析失败" else ""))
                }
            } catch (e: Throwable) {
                mainHandler.post {
                    fetchingSubs.remove(sub.id)
                    refreshSubscriptions()
                    toast("订阅拉取失败：${e.message?.take(120)}")
                }
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }

    // ---------- 批量连通性测试 ----------
    private fun startConnectivity(selectedOnly: Boolean) {
        if (testing || pinging) { toast("正在测试，先停止"); return }
        val queue = if (selectedOnly) nodes.filter { selectedIds.contains(it.id) }
        else filteredNodes()
        if (queue.isEmpty()) {
            toast(if (selectedOnly) "先勾选节点" else "当前筛选没有节点")
            return
        }
        showConnectivityModeDialog("批量测试连接（${queue.size} 个节点）", queue)
    }

    /** 单节点测连接：与批量一样可选模式（TCP+真连接/仅TCP/仅真连接），记住上次选择 */
    private fun startSingleConnectivity(node: Node) {
        if (testing || pinging) { toast("正在测试，先停止"); return }
        showConnectivityModeDialog("测连接：${node.title()}", listOf(node))
    }

    /** 连通性模式选择弹窗：单选列表默认勾上次选择，点「开始测试」执行并保存选择 */
    private fun showConnectivityModeDialog(title: String, queue: List<Node>) {
        val modes = arrayOf(
            "TCP + 真连接（推荐，先筛死IP再实测）",
            "仅 TCP Ping（快，只测端口通不通）",
            "仅真连接（经节点实测，最准）"
        )
        var chosen = settings.connectivityMode.coerceIn(0, 2)
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(modes, chosen) { _, which -> chosen = which }
            .setPositiveButton("开始测试") { _, _ ->
                settings.connectivityMode = chosen
                store.settings = settings
                runConnectivity(queue, chosen)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun runConnectivity(queue: List<Node>, mode: Int) {
        pinging = true
        stopRequested = false
        if (::pingStopButton.isInitialized) {
            pingStopButton.isEnabled = true
            pingStopButton.alpha = 1f
        }
        pingProgress.visibility = View.VISIBLE
        pingProgress.isIndeterminate = false
        pingProgress.max = queue.size
        pingProgress.progress = 0
        pingStatusText.text = "正在测试连接 0/${queue.size} …"
        queue.forEach { it.liveState = 1; it.liveNote = ""; updateNodeBadge(it) }
        TestService.start(this, "批量测试连接中（${queue.size} 个节点）")
        acquireWakeLock()
        AppLog.run("批量连通性开始：${queue.size}个 模式=$mode")
        testExecutor.execute {
            runCatching { Core.init(this) }
            var okSoFar = 0
            var failSoFar = 0
            val pingStartAt = System.currentTimeMillis()
            try {
                val results = connectivity.batch(
                    queue, mode, settings.fragmentMode, settings.echMode,
                    concurrency = settings.connectivityConcurrency.coerceIn(1, 32),
                    onStart = { index, total, node ->
                        mainHandler.post {
                            node.liveState = 2
                            updateNodeBadge(node)
                            pingStatusText.text =
                                "正在测 $index/$total：${node.title()}" +
                                    "（通 $okSoFar · 不通 $failSoFar）"
                        }
                    },
                    onProgress = { done, total, node, result ->
                    mainHandler.post {
                        val target = nodes.firstOrNull { it.id == result.nodeId }
                        if (target != null) {
                            target.tcpPingMs = result.tcpMs
                            target.httpPingMs = result.httpMs
                            target.pingStatus =
                                if (result.ok) PingStatus.OK else PingStatus.FAIL
                            target.pingCheckedAt = System.currentTimeMillis()
                            target.pingExitIp = result.exitIp
                            target.pingFailReason = result.error
                            target.liveState = 0
                            updateNodeBadge(target)
                        }
                        if (result.ok) okSoFar++ else failSoFar++
                        pingProgress.progress = done
                        val etaSec = if (done in 1 until total) {
                            val elapsed = (System.currentTimeMillis() - pingStartAt) / 1000.0
                            (elapsed / done * (total - done)).toInt()
                        } else 0
                        pingStatusText.text =
                            "测试连接 $done/$total（通 $okSoFar · 不通 $failSoFar）" +
                            (if (etaSec > 0) "，预计还需约 ${etaSec} 秒" else "") +
                            "：${node.title()} " +
                            ConnectivityLogic.gradeText(
                                if (result.ok) PingStatus.OK else PingStatus.FAIL,
                                if (result.httpMs > 0) result.httpMs else result.tcpMs
                            )
                        // 徽章已原地实时更新；只更新计数文案，不整表重建
                        nodeCountText.text = nodeCountSummary(filteredNodes().size)
                        if (done % 10 == 0 || done == total) store.nodes = nodes
                    }
                    }
                )
                mainHandler.post {
                    queue.forEach {
                        if (it.liveState == 1 || it.liveState == 2) {
                            it.liveState = 0; updateNodeBadge(it)
                        }
                    }
                    store.nodes = nodes
                    refreshNodes()
                    val ok = results.count { it.ok }
                    pingStatusText.text =
                        "连接测试完成：通 $ok / 不通 ${results.size - ok}（共 ${results.size} 个）" +
                            "。可点「只看通的」或按延迟排序。"
                    toast("连接测试完成：通 $ok 个")
                }
            } catch (e: Throwable) {
                AppLog.crash(e, "批量连通性")
                mainHandler.post { toast("连接测试异常：${e.message?.take(120)}") }
            } finally {
                pinging = false
                mainHandler.post {
                    pingProgress.visibility = View.GONE
                    if (::pingStopButton.isInitialized) {
                        pingStopButton.isEnabled = false
                        pingStopButton.alpha = 0.45f
                    }
                    TestService.stop(this)
                    releaseWakeLock()
                }
            }
        }
    }

    // ---------- 测速页 ----------
    private fun buildTestPage(): View {
        val content = LinearLayout(this)
        content.addView(sectionTitle("当前节点"))
        val nodeCardContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        currentNodeText = bodyText("未选择节点", 16f).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        nodeCardContent.addView(currentNodeText)
        nodeCardContent.addView(hint("APP 内嵌 Xray 核心直接连接所选节点测速，不用开 v2rayNG，不开 VPN，不影响其他应用。"))
        nodeCardContent.addView(tonalButton("测当前节点连接") {
            val node = currentNode()
            if (node == null) toast("先导入并选择节点")
            else startSingleConnectivity(node)
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(6), dp(4), dp(4)) } })
        content.addView(card(nodeCardContent))

        // 大速度仪表卡
        val gaugeContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(18), dp(16), dp(14))
        }
        phaseText = hint("就绪").apply { gravity = Gravity.CENTER }
        gaugeContent.addView(phaseText)
        bigSpeedText = TextView(this).apply {
            text = "0.00"
            textSize = 56f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(color(com.google.android.material.R.attr.colorPrimary))
            gravity = Gravity.CENTER
        }
        gaugeContent.addView(bigSpeedText)
        gaugeContent.addView(hint("MB/s（当前速度）").apply { gravity = Gravity.CENTER })
        liveDetailText = bodyText("", 14f).apply { gravity = Gravity.CENTER }
        gaugeContent.addView(liveDetailText)
        testProgress = LinearProgressIndicator(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(4), dp(8), dp(4), dp(4))
            }
        }
        gaugeContent.addView(testProgress)
        curveView = CurveView(this)
        curveView.layoutParams = LinearLayout.LayoutParams(-1, dp(150))
        gaugeContent.addView(curveView)
        content.addView(card(gaugeContent))

        content.addView(primaryButton("测当前节点") { startSingleTest() })
        content.addView(row(
            tonalButton("批量测选中") { startBatch(selectedOnly = true) },
            tonalButton("批量测筛选") { startBatch(selectedOnly = false) }
        ))
        compareCheck = MaterialCheckBox(this).apply {
            text = "批量测时分片开/关各测一轮对比"
            isChecked = settings.batchFragmentCompare
            minHeight = dp(52)
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        content.addView(compareCheck)
        content.addView(tonalButton("停止测速") {
            stopRequested = true
            engine.stop()
            connectivity.stop()
            phaseText.text = "正在停止 …"
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6)) } })
        content.addView(hint(
            "批量测速默认只测连通性通过的节点，不通的自动跳过。" +
                "批量参数：每节点 ${settings.batchDurationSec} 秒 / ${settings.batchConnections} 连接 / " +
                "上限 ${settings.batchCapMB} MB（设置页可改），开始前提示预计总流量。"
        ))

        content.addView(sectionTitle("测速设置"))
        sourceSpinner = spinner(
            listOf("测速源·Cloudflare", "测速源·东京 LibreSpeed", "测速源·自定义 URL"),
            settings.sourceIndex
        )
        content.addView(sourceSpinner)
        val (customLayout, customUrlEdit) =
            input("自定义测速文件 URL（https://…）", settings.customUrl)
        customLayout.visibility =
            if (settings.sourceIndex == 2) View.VISIBLE else View.GONE
        sourceSpinner.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?, view: View?, position: Int, id: Long
                ) {
                    customLayout.visibility =
                        if (position == 2) View.VISIBLE else View.GONE
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        content.addView(customLayout)
        customUrlEdit.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                settings.customUrl = customUrlEdit.text.toString().trim()
                store.settings = settings
            }
        }
        content.addView(bodyText("单节点参数（连接数 1-16）"))
        val (durationLayout, duration) =
            paramInput("时长（秒）", settings.durationSec.toString())
        val (connectionsLayout, connections) =
            paramInput("连接数", settings.connections.toString())
        val (capLayout, cap) =
            paramInput("流量上限（MB）", settings.capMB.toString())
        durationEdit = duration; connectionsEdit = connections; capEdit = cap
        // 一行三等分排完，不再两行
        content.addView(row(durationLayout, connectionsLayout, capLayout))

        // TLS 分片 + ECH 一行两等分，标签写进选项里
        fragmentSpinner = spinner(
            listOf("分片·自动", "分片·强制开", "分片·强制关"), settings.fragmentMode
        )
        echSpinner = spinner(listOf("ECH·按订阅", "ECH·强制关"), settings.echMode)
        listOf(fragmentSpinner, echSpinner).forEach { sp ->
            sp.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(4), dp(6), dp(4), dp(6))
            }
        }
        content.addView(row(fragmentSpinner, echSpinner))

        content.addView(sectionTitle("结果"))
        resultText = bodyText("暂无结果", 14f)
        content.addView(card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(resultText)
        }))
        content.addView(tonalButton("复制本次结果") {
            if (lastResultCopy.isBlank()) toast("还没有结果")
            else copyToClipboard(lastResultCopy)
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6)) } })
        return pageScroll(content)
    }

    private fun currentNode(): Node? = nodes.firstOrNull { it.id == currentNodeId }

    private fun refreshCurrentNode() {
        if (!::currentNodeText.isInitialized) return
        val node = currentNode()
        currentNodeText.text = if (node == null) "未选择节点（先到节点页导入）"
        else "${node.title()}\n${node.endpoint()} · ${node.subtitle()}" +
            if (node.pingStatus == PingStatus.OK) {
                val ms = if (node.httpPingMs > 0) node.httpPingMs else node.tcpPingMs
                "\n连通性：通（${ms}ms）"
            } else if (node.pingStatus == PingStatus.FAIL) "\n连通性：不通（建议先测连接）"
            else "\n连通性：未测"
    }

    private fun readTestParams(batch: Boolean): Triple<Int, Int, Int> {
        settings.sourceIndex = sourceSpinner.selectedItemPosition
        settings.fragmentMode = fragmentSpinner.selectedItemPosition
        settings.echMode = echSpinner.selectedItemPosition
        settings.batchFragmentCompare = compareCheck.isChecked
        store.settings = settings
        return if (batch) {
            Triple(
                settings.batchDurationSec,
                settings.batchConnections.coerceIn(1, 16),
                settings.batchCapMB
            )
        } else {
            // 单节点参数只读单节点输入框并持久化，绝不串用批量参数
            val rawConn = connectionsEdit.text.toString().toIntOrNull() ?: 4
            if (rawConn > 16) toast("连接数上限 16，已按 16 执行")
            settings.durationSec =
                durationEdit.text.toString().toIntOrNull()?.coerceIn(3, 600) ?: 20
            settings.connections = rawConn.coerceIn(1, 16)
            settings.capMB =
                capEdit.text.toString().toIntOrNull()?.coerceIn(10, 10000) ?: 200
            // 把实际生效值回写输入框，空/0/超大不再悄悄变数
            durationEdit.setText(settings.durationSec.toString())
            connectionsEdit.setText(settings.connections.toString())
            capEdit.setText(settings.capMB.toString())
            store.settings = settings
            Triple(settings.durationSec, settings.connections, settings.capMB)
        }
    }

    private fun startSingleTest() {
        if (testing || pinging) { toast("正在测试，先停止"); return }
        val node = currentNode()
        if (node == null) { toast("先导入并选择节点"); return }
        val (duration, connections, cap) = readTestParams(batch = false)
        runQueue(listOf(node), duration, connections, cap, compareFragment = false)
    }

    private fun startBatch(selectedOnly: Boolean) {
        if (testing || pinging) { toast("正在测试，先停止"); return }
        val all = if (selectedOnly) nodes.filter { selectedIds.contains(it.id) }
        else filteredNodes()
        if (all.isEmpty()) {
            toast(if (selectedOnly) "先在节点页勾选节点" else "当前筛选没有节点")
            return
        }
        // 只测连通性通过的，不通的自动跳过
        val (queue, skipped, hasUntested) = ConnectivityLogic.speedQueue(all)
        if (queue.isEmpty()) {
            toast("这些节点连通性都不通，先换节点或重新测试连接")
            return
        }
        val (duration, connections, cap) = readTestParams(batch = true)
        val rounds = if (settings.batchFragmentCompare) 2 else 1
        val estMB = queue.size * cap * rounds
        val message = StringBuilder()
        message.append("共 ${queue.size} 个节点")
        if (skipped > 0) message.append("（已跳过 $skipped 个不通节点）")
        if (hasUntested) message.append("\n含未测连通性的节点，建议先在节点页「批量测试连接」筛选。")
        if (rounds == 2) message.append("\n分片开/关各一轮。")
        message.append("\n每节点上限 $cap MB，预计最多消耗约 $estMB MB 流量。继续？")
        MaterialAlertDialogBuilder(this)
            .setTitle("批量测速确认")
            .setMessage(message.toString())
            .setPositiveButton("开始") { _, _ ->
                runQueue(queue, duration, connections, cap, settings.batchFragmentCompare)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun rankingText(records: List<HistoryRecord>): String {
        val ranked = records.filter { it.error.isBlank() }
            .sortedByDescending { it.stableMBps }
        val sb = StringBuilder("批量排名（实时，按稳定平均）：\n")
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
        return sb.toString()
    }

    private fun runQueue(
        queue: List<Node>, duration: Int, connections: Int, cap: Int,
        compareFragment: Boolean
    ) {
        testing = true
        stopRequested = false
        val source = Sources.byIndex(settings.sourceIndex, settings.customUrl)
        if (settings.sourceIndex == 2 &&
            !settings.customUrl.startsWith("https://") &&
            !settings.customUrl.startsWith("http://")
        ) {
            testing = false
            toast("先填自定义测速 URL（https:// 开头）")
            return
        }
        resultText.text = "测速中 …"
        queue.forEach { it.liveState = 1; it.liveSpeedMBps = 0.0; updateNodeBadge(it) }
        testProgress.visibility = View.VISIBLE
        testProgress.isIndeterminate = false
        testProgress.max = queue.size * if (compareFragment) 2 else 1
        testProgress.progress = 0
        TestService.start(this, "节点测速中（${queue.size} 个节点）")
        acquireWakeLock()
        testExecutor.execute {
            runCatching { Core.init(this) }
            val records = mutableListOf<HistoryRecord>()
            try {
                val totalRounds = queue.size * if (compareFragment) 2 else 1
                var round = 0
                outer@ for (node in queue) {
                    val fragmentModes = if (compareFragment) listOf(true, false)
                    else listOf(XrayConfig.fragmentEnabled(node, settings.fragmentMode))
                    for (fragmentOn in fragmentModes) {
                        round++
                        val echOn = XrayConfig.echEnabled(node, settings.echMode)
                        mainHandler.post {
                            node.liveState = 3
                            node.liveSpeedMBps = 0.0
                            updateNodeBadge(node)
                            testProgress.progress = round - 1
                            curveView.points = emptyList()
                            bigSpeedText.text = "0.00"
                            liveDetailText.text = ""
                            phaseText.text =
                                "第 $round/$totalRounds：${node.title()} ${node.endpoint()}" +
                                    "（分片${if (fragmentOn) "开" else "关"}）"
                        }
                        val outcome = engine.runTest(
                            node, source, duration, connections, cap, fragmentOn, echOn,
                            onLive = { live ->
                                // 合并 UI 刷新，避免主线程被回调刷爆
                                if (livePending.compareAndSet(false, true)) {
                                    mainHandler.post {
                                        livePending.set(false)
                                        bigSpeedText.text =
                                            HistoryRecord.fmt(live.currentMBps)
                                        liveDetailText.text =
                                            "${HistoryRecord.fmt(live.currentMBps * 8)} Mbps" +
                                                "｜最大 ${HistoryRecord.fmt(live.maxMBps)} MB/s\n" +
                                                "已下载 ${HistoryRecord.fmt(live.downloadedMB)} MB" +
                                                "｜${HistoryRecord.fmt(live.elapsedSec)} 秒"
                                        curveView.points = live.curve
                                        node.liveSpeedMBps = live.currentMBps
                                        updateNodeBadge(node)
                                    }
                                }
                            },
                            onPhase = { phase ->
                                mainHandler.post {
                                    phaseText.text =
                                        "第 $round/$totalRounds：${node.title()} — $phase"
                                }
                            }
                        )
                        val record = HistoryRecord(
                            id = System.nanoTime() + round,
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
                            exitColo = outcome.exitColo, error = outcome.error,
                            stopReason = outcome.stopReason,
                            limitDurationSec = duration, limitCapMB = cap
                        )
                        records.add(record)
                        mainHandler.post {
                            history.add(0, record)
                            if (history.size > 500) {
                                history = history.take(500).toMutableList()
                            }
                            store.history = history
                            if (outcome.error.isBlank()) {
                                node.lastStableMBps = outcome.stableMBps
                                node.lastTestAt = record.time
                                node.pingStatus = PingStatus.OK
                                if (outcome.latencyMinMs > 0) {
                                    node.httpPingMs = outcome.latencyMinMs
                                }
                                store.nodes = nodes
                            }
                            if (outcome.error.isBlank()) {
                                node.liveState = 4
                            } else {
                                node.liveState = 5
                                node.liveNote = outcome.error
                            }
                            updateNodeBadge(node)
                            testProgress.progress = round
                            refreshHistory()
                            refreshCurrentNode()
                            if (queue.size > 1) {
                                val rankedText = rankingText(records)
                                resultText.text = rankedText
                                lastResultCopy = rankedText
                            } else {
                                lastResultCopy = record.copyText()
                                resultText.text = record.copyText()
                            }
                        }
                        if (stopRequested) break@outer
                    }
                }
            } catch (e: Throwable) {
                AppLog.crash(e, "测速队列")
                mainHandler.post { toast("测速异常：${e.message?.take(120)}") }
            } finally {
                mainHandler.post {
                    testing = false
                    testProgress.visibility = View.GONE
                    TestService.stop(this)
                    releaseWakeLock()
                    phaseText.text = "测速完成（${records.size} 条记录）" +
                        (records.lastOrNull()?.stopReason?.takeIf { it.isNotBlank() }
                            ?.let { " · $it" } ?: "")
                    queue.forEach {
                        if (it.liveState == 1 || it.liveState == 3) it.liveState = 0
                    }
                    if (records.size > 1) {
                        val rankedText = rankingText(records)
                        resultText.text = rankedText
                        lastResultCopy = rankedText
                    }
                    refreshNodes()
                    refreshHistory()
                }
            }
        }
    }

    // ---------- 历史页 ----------
    private fun buildHistoryPage(): View {
        val content = LinearLayout(this)
        content.addView(sectionTitle("按节点对比"))
        content.addView(hint("每个 address 的最佳稳定速度与最近一次结果"))
        compareText = bodyText("", 13.5f)
        content.addView(card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(compareText)
        }))
        content.addView(sectionTitle("测速历史"))
        val (filterLayout, filter) = input("按 address / 节点名筛选")
        historyFilterEdit = filter
        filterLayout.layoutParams = LinearLayout.LayoutParams(0, -2, 1.6f).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6))
        }
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {
                refreshHistory()
            }
            override fun afterTextChanged(e: Editable?) {}
        })
        content.addView(row(
            filterLayout,
            tonalButton("清空历史") {
                MaterialAlertDialogBuilder(this)
                    .setTitle("清空全部测速历史？")
                    .setPositiveButton("清空") { _, _ ->
                        history.clear(); store.history = history; refreshHistory()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        ))
        historyLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(historyLayout)
        return pageScroll(content)
    }

    private fun refreshHistory() {
        if (!::historyLayout.isInitialized) return
        val byAddress = history.filter { it.error.isBlank() }
            .groupBy { "${it.address}:${it.port}" }
        compareText.text = if (byAddress.isEmpty()) "暂无成功记录"
        else byAddress.entries
            .sortedByDescending { (_, records) -> records.maxOf { it.stableMBps } }
            .joinToString("\n") { (addr, records) ->
                val best = records.maxByOrNull { it.stableMBps }!!
                val latest = records.maxByOrNull { it.time }!!
                "$addr\n测 ${records.size} 次 · 最高稳定 ${HistoryRecord.fmt(best.stableMBps)} MB/s" +
                    " · 最近 ${HistoryRecord.fmt(latest.stableMBps)} MB/s（${latest.nodeName}）"
            }

        val keyword = historyFilterEdit.text.toString().trim().lowercase()
        val list = history.filter {
            keyword.isBlank() || it.address.lowercase().contains(keyword) ||
                it.nodeName.lowercase().contains(keyword)
        }
        historyLayout.removeAllViews()
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
        if (list.isEmpty()) {
            historyLayout.addView(card(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, -2)
                setPadding(dp(20), dp(28), dp(20), dp(28))
                addView(bodyText(
                    if (keyword.isBlank()) "暂无记录" else "筛选无结果", 16f
                ).apply { gravity = Gravity.CENTER })
                addView(hint(
                    if (keyword.isBlank()) "测速完成后结果会出现在这里"
                    else "换个关键词，或清空筛选看全部历史"
                ).apply {
                    gravity = Gravity.CENTER
                })
            }))
            return
        }
        for (record in list.take(200)) {
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(8))
            }
            inner.addView(bodyText(
                "${fmt.format(Date(record.time))}  ${record.nodeName}", 15f
            ).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) })
            inner.addView(hint("${record.address}:${record.port}"))
            inner.addView(bodyText(
                record.copyText().lines().drop(2).joinToString("\n"), 13.5f
            ))
            inner.addView(row(
                textButton("复制") { copyToClipboard(record.copyText()) },
                textButton("删除", danger = true) {
                    history.remove(record); store.history = history; refreshHistory()
                }
            ))
            historyLayout.addView(card(inner))
        }
    }

    // ---------- 设置页 ----------
    private fun buildSettingsPage(): View {
        val content = LinearLayout(this)
        content.addView(sectionTitle("批量测速默认参数"))
        content.addView(hint("每节点时长（秒）/ 连接数 / 流量上限（MB），批量测速时使用。"))
        val (bdLayout, batchDuration) =
            paramInput("时长（秒）", settings.batchDurationSec.toString())
        val (bcLayout, batchConnections) =
            paramInput("连接数", settings.batchConnections.toString())
        val (bcapLayout, batchCap) =
            paramInput("流量上限（MB）", settings.batchCapMB.toString())
        // 一行三等分排完，不再两行
        content.addView(row(bdLayout, bcLayout, bcapLayout))
        content.addView(tonalButton("保存批量参数") {
            settings.batchDurationSec =
                batchDuration.text.toString().toIntOrNull()?.coerceIn(3, 120) ?: 10
            settings.batchConnections =
                batchConnections.text.toString().toIntOrNull()?.coerceIn(1, 16) ?: 4
            settings.batchCapMB =
                batchCap.text.toString().toIntOrNull()?.coerceIn(10, 2000) ?: 50
            batchDuration.setText(settings.batchDurationSec.toString())
            batchConnections.setText(settings.batchConnections.toString())
            batchCap.setText(settings.batchCapMB.toString())
            store.settings = settings
            toast("已保存（时长3-120秒/连接1-16/上限10-2000MB）")
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6)) } })

        content.addView(sectionTitle("连通性测试"))
        content.addView(hint("真连接并发数（单核心多出站并发，默认 16；网络差可调小，机器强可调大，上限 32）。"))
        val (ccLayout, concurrencyInput) =
            paramInput("真连接并发数", settings.connectivityConcurrency.toString())
        content.addView(row(
            ccLayout,
            tonalButton("保存并发数") {
                settings.connectivityConcurrency =
                    concurrencyInput.text.toString().toIntOrNull()?.coerceIn(1, 32) ?: 16
                concurrencyInput.setText(settings.connectivityConcurrency.toString())
                store.settings = settings
                toast("已保存，真连接并发 ${settings.connectivityConcurrency}")
            }.apply { minHeight = dp(52) }
        ))

        content.addView(sectionTitle("更新"))
        val autoUpdateSwitch = SwitchMaterial(this).apply {
            text = "启动时自动检查更新"
            isChecked = settings.autoCheckUpdate
            minHeight = dp(56)
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            setOnCheckedChangeListener { _, checked ->
                settings.autoCheckUpdate = checked
                store.settings = settings
            }
        }
        content.addView(autoUpdateSwitch)
        val updateStatus = hint("")
        lateinit var updateButton: MaterialButton
        updateButton = tonalButton("立即检查更新") {
            updateButton.isEnabled = false
            updateButton.text = "检查中 …"
            updateStatus.text = "正在连接 GitHub 检查新版 …"
            ioExecutor.execute {
                val result = runCatching {
                    Updater.check(this) { stage ->
                        mainHandler.post { updateStatus.text = stage }
                    }
                }.getOrElse {
                    UpdateCheckResult.Failed(describeUpdateError(it))
                }
                mainHandler.post {
                    updateButton.isEnabled = true
                    updateButton.text = "立即检查更新"
                    when (result) {
                        is UpdateCheckResult.Available -> {
                            updateStatus.text = "发现新版 v${result.info.version}"
                            showUpdateDialog(result.info)
                        }
                        is UpdateCheckResult.UpToDate -> {
                            updateStatus.text = "已是最新版 v${result.currentVersion}"
                            toast("已是最新版 v${result.currentVersion}")
                        }
                        is UpdateCheckResult.Failed -> {
                            updateStatus.text = "检查失败：${result.reason}，可重试"
                            toast("检查更新失败：${result.reason}")
                        }
                    }
                }
            }
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6)) } }
        content.addView(updateButton)
        content.addView(updateStatus)

        content.addView(sectionTitle("日志"))
        content.addView(hint(
            "闪退或测速异常时，把崩溃日志复制发给小周即可定位。" +
                if (AppLog.hasCrash()) "（检测到崩溃日志）" else ""
        ))
        content.addView(row(
            tonalButton("运行日志") { showLogDialog("运行日志", AppLog.readRun()) }
                .apply { minHeight = dp(48) },
            tonalButton("崩溃日志") { showLogDialog("崩溃日志", AppLog.readCrash()) }
                .apply { minHeight = dp(48) },
            tonalButton("复制日志") { copyToClipboard(AppLog.readCrash()) }
                .apply { minHeight = dp(48) },
            tonalButton("清空日志") {
                AppLog.clearAll()
                toast("日志已清空")
            }.apply { minHeight = dp(48) }
        ))

        content.addView(sectionTitle("关于"))
        content.addView(card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(bodyText("小周节点测速 v${Updater.currentVersion(this@MainActivity)}", 16f)
                .apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) })
            addView(hint(
                "xiaozhou 出品。内嵌 Xray 核心（AndroidLibXrayLite），" +
                    "只开本地代理给自己测速，不开 VPN、不影响其他应用。\n" +
                    "节点凭据只存本机私有存储，不上传、不显示明文。\n" +
                    "出口 IP 是流量出节点后的地址，不等于 address 入口 IP。"
            ))
            val coreVersionText = hint("核心版本：查询中 …")
            addView(coreVersionText)
            ioExecutor.execute {
                runCatching { Core.init(this@MainActivity) }
                val v = Core.version()
                mainHandler.post { coreVersionText.text = "核心版本：$v" }
            }
        }))
        return pageScroll(content)
    }

    private fun showLogDialog(title: String, text: String) {
        val scroll = ScrollView(this)
        val tv = TextView(this).apply {
            this.text = text.takeLast(20000)
            textSize = 12f
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextIsSelectable(true)
        }
        scroll.addView(tv)
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("复制全部") { _, _ -> copyToClipboard(text) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        MaterialAlertDialogBuilder(this)
            .setTitle("发现新版 v${info.version}")
            .setMessage(
                "当前 v${Updater.currentVersion(this)}，新版 v${info.version}" +
                    (if (info.apkSize > 0) "（${info.apkSize / 1048576} MB）" else "") +
                    "\n\n${info.notes.replace(Regex("^#+\\s*", RegexOption.MULTILINE), "").take(800)}"
            )
            .setPositiveButton("下载并安装") { _, _ -> downloadAndInstall(info) }
            .setNegativeButton("以后再说", null)
            .show()
    }

    private fun downloadAndInstall(info: UpdateInfo) {
        if (!Updater.canInstall(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("需要允许安装未知应用")
                .setMessage("请在系统设置里允许「小周节点测速」安装应用，然后回来重新点检查更新。")
                .setPositiveButton("去设置") { _, _ -> Updater.requestInstallPermission(this) }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        toast("正在下载更新 …")
        ioExecutor.execute {
            try {
                var lastShown = -10
                val file = Updater.downloadApk(this, info) { prog ->
                    mainHandler.post {
                        val speedText = if (prog.speedBps > 0) {
                            " · ${"%.1f".format(prog.speedBps / 1048576.0)} MB/s"
                        } else ""
                        phaseText.text = if (prog.totalBytes > 0 && prog.doneBytes > 0) {
                            "${prog.stage} ${prog.percent}%$speedText"
                        } else prog.stage
                        if (prog.percent - lastShown >= 25 && prog.percent > 0) {
                            lastShown = prog.percent
                            toast("下载更新 ${prog.percent}%（${prog.sourceName}）")
                        }
                    }
                }
                mainHandler.post {
                    toast("下载完成，调起安装")
                    runCatching { Updater.installApk(this, file) }
                        .onFailure { toast("调起安装失败：${it.message?.take(100)}") }
                }
            } catch (e: Throwable) {
                mainHandler.post { toast("下载更新失败：${e.message?.take(120)}") }
            }
        }
    }
}

/** 速度曲线（主题色、带网格与峰值标注） */
class CurveView(context: Context) : View(context) {
    var points: List<Double> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val primary = MaterialColors.getColor(
            this, com.google.android.material.R.attr.colorPrimary, Color.BLUE
        )
        val gridColor = MaterialColors.getColor(
            this, com.google.android.material.R.attr.colorOutline, Color.GRAY
        )
        val gridPaint = Paint().apply {
            color = gridColor
            alpha = 60
            strokeWidth = 1f
        }
        for (i in 1..3) {
            val y = height * i / 4f
            canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
        }
        if (points.size < 2) {
            val textPaint = Paint().apply {
                color = gridColor
                textSize = 36f
                isAntiAlias = true
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("速度曲线", width / 2f, height / 2f, textPaint)
            return
        }
        val maxValue = (points.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        val stepX = width.toFloat() / (points.size - 1).coerceAtLeast(1)
        val path = android.graphics.Path()
        var prevX = 0f
        var prevY = 0f
        points.forEachIndexed { i, v ->
            val x = i * stepX
            val y = height - (v / maxValue).toFloat() * (height - 24) - 12
            if (i == 0) {
                path.moveTo(x, y)
            } else {
                // 二次贝塞尔平滑曲线
                path.quadTo(prevX, prevY, (prevX + x) / 2f, (prevY + y) / 2f)
                if (i == points.size - 1) path.lineTo(x, y)
            }
            prevX = x; prevY = y
        }
        val fillPath = android.graphics.Path(path)
        fillPath.lineTo(width.toFloat(), height.toFloat())
        fillPath.lineTo(0f, height.toFloat())
        fillPath.close()
        canvas.drawPath(fillPath, Paint().apply {
            color = primary
            alpha = 40
            style = Paint.Style.FILL
        })
        canvas.drawPath(path, Paint().apply {
            color = primary
            strokeWidth = 5f
            style = Paint.Style.STROKE
            isAntiAlias = true
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        })
        val labelPaint = Paint().apply {
            color = gridColor
            textSize = 30f
            isAntiAlias = true
        }
        canvas.drawText(
            "峰值 ${HistoryRecord.fmt(maxValue)} MB/s", 12f, 40f, labelPaint
        )
    }
}
