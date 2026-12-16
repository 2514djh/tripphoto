package com.c.tripphoto

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.c.tripphoto.camera.CameraManager
import com.c.tripphoto.data.KnowledgeDb
import com.c.tripphoto.data.KnowledgeSeeder
import com.c.tripphoto.engine.DiagnosisEngine
import com.c.tripphoto.engine.PlanEngine
import com.c.tripphoto.model.FilterInfo
import com.c.tripphoto.model.Framing
import com.c.tripphoto.model.Knowledge
import com.c.tripphoto.model.Plan
import com.c.tripphoto.model.Rule
import com.c.tripphoto.model.SceneFeatures
import com.c.tripphoto.model.ShootStyle
import com.c.tripphoto.sensors.TiltMonitor
import com.c.tripphoto.ui.BubbleContainer
import com.c.tripphoto.ui.GuideOverlayView
import com.c.tripphoto.vision.FrameAnalyzer
import java.io.File
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: GuideOverlayView
    private lateinit var bubbles: BubbleContainer
    private lateinit var statusText: TextView
    private lateinit var btnExit: TextView
    private lateinit var zoomScroll: HorizontalScrollView
    private lateinit var zoomRow: LinearLayout
    private lateinit var guidePanel: LinearLayout
    private lateinit var planRow: LinearLayout
    private lateinit var planDetail: TextView
    private lateinit var planWhy: TextView
    private lateinit var btnNext: Button
    private lateinit var filterChip: TextView
    private lateinit var btnShutter: Button
    private lateinit var filterScroll: HorizontalScrollView
    private lateinit var filterRow: LinearLayout
    private lateinit var evBox: LinearLayout
    private lateinit var evMinus: Button
    private lateinit var evValue: TextView
    private lateinit var evPlus: Button
    // v3：诊断指引区
    private lateinit var diagBox: LinearLayout
    private lateinit var diagMain: TextView
    private lateinit var diagSecondary: TextView

    private lateinit var cameraManager: CameraManager
    private lateinit var tiltMonitor: TiltMonitor
    private lateinit var analyzer: FrameAnalyzer

    private var engine: PlanEngine? = null
    private var knowledge: Knowledge? = null
    private var displayStyles: List<ShootStyle> = emptyList()
    private var displayIndex = 0
    private var currentPlan: Plan? = null
    private var lastBubbleSig = ""
    private var lastBubbleTime = 0L
    private var lastFilterSig = ""
    private var lastMainId = ""
    private var lastPersonX = 0.5f
    private var lastDetected = false

    // v2 状态
    private var guideVisible = true
    private var zoomBuilt = false
    private var zoomStops: List<Float> = emptyList()
    private var zoomChips: List<TextView> = emptyList()
    private var evIdx = 0
    private var evRange: IntRange = 0..0
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastPlanStripSig = ""

    // v3 状态
    private var diagEngine: DiagnosisEngine? = null
    private var currentMainRule: Rule? = null
    private var lastDiagSig = ""

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else statusText.text = getString(R.string.need_camera_perm)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        overlay = findViewById(R.id.overlay)
        bubbles = findViewById(R.id.bubbles)
        statusText = findViewById(R.id.statusText)
        btnExit = findViewById(R.id.btnExit)
        zoomScroll = findViewById(R.id.zoomScroll)
        zoomRow = findViewById(R.id.zoomRow)
        guidePanel = findViewById(R.id.guidePanel)
        planRow = findViewById(R.id.planRow)
        planDetail = findViewById(R.id.planDetail)
        planWhy = findViewById(R.id.planWhy)
        btnNext = findViewById(R.id.btnNext)
        filterChip = findViewById(R.id.filterChip)
        btnShutter = findViewById(R.id.btnShutter)
        filterScroll = findViewById(R.id.filterScroll)
        filterRow = findViewById(R.id.filterRow)
        evBox = findViewById(R.id.evBox)
        evMinus = findViewById(R.id.evMinus)
        evValue = findViewById(R.id.evValue)
        evPlus = findViewById(R.id.evPlus)
        diagBox = findViewById(R.id.diagBox)
        diagMain = findViewById(R.id.diagMain)
        diagSecondary = findViewById(R.id.diagSecondary)

        // v3.2：取景卡圆角裁切（Doka 式 inset 卡片）
        findViewById<android.view.View>(R.id.previewCard).apply {
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                    val r = 28f * resources.displayMetrics.density
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            clipToOutline = true
        }

        tiltMonitor = TiltMonitor(this)

        // 后台线程：建库 + 写入知识库 + 加载到内存
        Thread {
            try {
                val db = KnowledgeDb(applicationContext)
                KnowledgeSeeder.seedIfNeeded(db)
                val kb = KnowledgeSeeder.load(db)
                db.close()
                runOnUiThread {
                    knowledge = kb
                    engine = PlanEngine(kb)
                    diagEngine = DiagnosisEngine(kb.rules) // v3：诊断引擎（规则为空时自然无输出）
                    statusText.text = getString(R.string.kb_ready)
                }
            } catch (e: Exception) {
                runOnUiThread { statusText.text = "知识库加载失败" }
            }
        }.start()

        analyzer = FrameAnalyzer(
            onResult = { f -> runOnUiThread { onFeatures(f) } },
            tiltProvider = { tiltMonitor.rollDeg },
            zoomProvider = { if (::cameraManager.isInitialized) cameraManager.zoomRatio else 1f }
        )
        cameraManager = CameraManager(this, this, previewView, analyzer)
        // v2：相机绑定成功后再生成变焦档位 / EV 步进器（回调在主线程）
        cameraManager.onCameraBound = {
            buildZoomStrip()
            setupEvStepper()
        }

        btnNext.setOnClickListener { cyclePlan() }
        btnShutter.setOnClickListener { takePhoto() }
        // v3：点主指引卡执行该规则的处方（变焦/EV/对焦提示）
        diagMain.setOnClickListener { executeRuleRx(currentMainRule) }
        filterChip.setOnClickListener {
            filterScroll.visibility =
                if (filterScroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        btnExit.setOnClickListener { toggleGuide() }
        setupTapToFocus()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        cameraManager.start()
        tiltMonitor.start()
    }

    override fun onResume() {
        super.onResume()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            tiltMonitor.start()
        }
    }

    override fun onPause() {
        super.onPause()
        tiltMonitor.stop()
    }

    override fun onDestroy() {
        cameraManager.shutdown()
        tiltMonitor.stop()
        super.onDestroy()
    }

    // ---------- v2：变焦条 ----------

    private fun buildZoomStrip() {
        try {
            val range = cameraManager.getZoomRange()
            val min = range.start
            val max = range.endInclusive
            val candidates = listOf(0.5f, 1.0f, 2.0f, 3.2f, 5.0f, 8.0f)
            val set = candidates.filter { it >= min - 0.01f && it <= max + 0.01f }.toMutableSet()
            set.add(1.0f.coerceIn(min, max)) // 必含 1.0x
            zoomStops = set.sorted()
            zoomRow.removeAllViews()
            val density = resources.displayMetrics.density
            zoomChips = zoomStops.map { stop ->
                TextView(this).apply {
                    text = formatZoom(stop)
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 14f
                    gravity = android.view.Gravity.CENTER
                    val hp = (14 * density).toInt()
                    val vp = (8 * density).toInt()
                    setPadding(hp, vp, hp, vp)
                    tag = stop
                    setOnClickListener { onZoomStopTapped(stop) }
                }.also { tv ->
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    lp.marginEnd = (6 * density).toInt()
                    zoomRow.addView(tv, lp)
                }
            }
            zoomBuilt = true
            zoomScroll.visibility = if (guideVisible) View.VISIBLE else View.GONE
            highlightZoomStop(cameraManager.zoomRatio)
        } catch (_: Exception) {
        }
    }

    private fun formatZoom(v: Float): String = when {
        v < 1f -> ".${(v * 10).toInt()}"
        v == 1f -> "1x"
        v % 1f == 0f -> "${v.toInt()}x"
        else -> "${v}x"
    }

    private fun onZoomStopTapped(stop: Float) {
        if (!cameraManager.setZoomRatio(stop)) {
            Toast.makeText(this, getString(R.string.not_supported), Toast.LENGTH_SHORT).show()
            return
        }
        highlightZoomStop(stop)
    }

    private fun highlightZoomStop(ratio: Float) {
        if (zoomChips.isEmpty()) return
        val density = resources.displayMetrics.density
        var best = 0
        var bestD = Float.MAX_VALUE
        zoomStops.forEachIndexed { i, s ->
            val d = abs(s - ratio)
            if (d < bestD) { bestD = d; best = i }
        }
        zoomChips.forEachIndexed { i, tv ->
            val bg = GradientDrawable().apply {
                setColor(if (i == best) 0xFFE8E8E8.toInt() else 0x00000000)
                cornerRadius = 16f * density
            }
            tv.background = bg
            tv.setTextColor(if (i == best) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            tv.setTypeface(tv.typeface, if (i == best) android.graphics.Typeface.BOLD
                else android.graphics.Typeface.NORMAL)
        }
    }

    // ---------- v2：方案胶片条 + 联动变焦 ----------

    private fun renderPlanStrip() {
        if (displayStyles.isEmpty()) return
        // 内容/选中项没变时跳过重建，避免每 500ms 闪烁重绘导致点选失手
        val sig = displayStyles.joinToString("|") { it.id } + "#$displayIndex"
        if (sig == lastPlanStripSig && planRow.childCount > 0) return
        lastPlanStripSig = sig
        planRow.removeAllViews()
        val density = resources.displayMetrics.density
        val nums = listOf("①", "②", "③")
        displayStyles.forEachIndexed { i, s ->
            val tv = TextView(this).apply {
                text = "${s.name} ${s.zoomLabel}"
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                val hp = (6 * density).toInt()
                val vp = (8 * density).toInt()
                setPadding(hp, vp, hp, vp)
                background = GradientDrawable().apply {
                    setColor(if (i == displayIndex) 0xFF49634F.toInt() else 0x66121814.toInt())
                    cornerRadius = 999f * density
                    setStroke((1 * density).toInt(),
                        if (i == displayIndex) 0xFFFFFFFF.toInt() else 0x33FFFFFF.toInt())
                }
                setOnClickListener { selectPlan(i) }
            }
            val lp = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            if (i < displayStyles.size - 1) lp.marginEnd = (8 * density).toInt()
            planRow.addView(tv, lp)
        }
    }

    /** 用户点选方案：刷新展示 + 自动切到该方案焦段（核心联动） */
    private fun selectPlan(i: Int) {
        if (displayStyles.isEmpty()) return
        displayIndex = i % displayStyles.size
        val shown = displayStyles[displayIndex]
        refreshPlanTexts(shown)
        renderPlanStrip()
        overlay.update(lastPersonX, targetXFor(shown.third), lastDetected, 0)
        if (!cameraManager.setZoomRatio(shown.zoomRatio)) {
            Toast.makeText(this, getString(R.string.not_supported), Toast.LENGTH_SHORT).show()
        } else {
            highlightZoomStop(shown.zoomRatio)
        }
    }

    private fun refreshPlanTexts(shown: ShootStyle) {
        planDetail.text = "机位：${shown.position} · ${shown.focal}（${shown.zoomHint}）· ${shown.params}"
        planWhy.text = "💡 ${shown.why} ｜适用：${shown.scene}"
    }

    private fun cyclePlan() {
        if (displayStyles.isEmpty()) return
        selectPlan((displayIndex + 1) % displayStyles.size)
    }

    // ---------- v2：EV 步进器 ----------

    private fun setupEvStepper() {
        try {
            if (!cameraManager.isExposureSupported()) {
                evBox.visibility = View.GONE
                return
            }
            evRange = cameraManager.getExposureRange()
            evIdx = 0
            updateEvLabel()
            evBox.visibility = if (guideVisible) View.VISIBLE else View.GONE
            evMinus.setOnClickListener { stepEv(-1) }
            evPlus.setOnClickListener { stepEv(1) }
        } catch (_: Exception) {
            evBox.visibility = View.GONE
        }
    }

    private fun stepEv(delta: Int) {
        val next = (evIdx + delta).coerceIn(evRange.first, evRange.last)
        if (next == evIdx) return
        if (cameraManager.setExposureCompensation(next)) {
            evIdx = next
            updateEvLabel()
        } else {
            Toast.makeText(this, getString(R.string.not_supported), Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateEvLabel() {
        evValue.text = when {
            evIdx > 0 -> "EV +$evIdx"
            evIdx < 0 -> "EV −${-evIdx}"
            else -> "EV 0"
        }
    }

    // ---------- v2：点按对焦 ----------

    private fun setupTapToFocus() {
        previewView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dt = System.currentTimeMillis() - downTime
                    val dist = abs(event.x - downX) + abs(event.y - downY)
                    val slop = 24 * resources.displayMetrics.density
                    if (dt < 400 && dist < slop) {
                        if (cameraManager.tapToFocus(event.x, event.y)) {
                            overlay.flashFocusRing(event.x, event.y)
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    // ---------- v2：退出/恢复引导 ----------

    private fun toggleGuide() {
        guideVisible = !guideVisible
        if (guideVisible) {
            overlay.setActive(true)
            bubbles.visibility = View.VISIBLE
            if (zoomBuilt) zoomScroll.visibility = View.VISIBLE
            guidePanel.visibility = View.VISIBLE
            if (evRange.first != evRange.last) evBox.visibility = View.VISIBLE
        } else {
            overlay.setActive(false)
            bubbles.visibility = View.GONE
            zoomScroll.visibility = View.GONE
            guidePanel.visibility = View.GONE
            Toast.makeText(this, getString(R.string.guide_hidden), Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- 原有流程 ----------

    private fun onFeatures(f: SceneFeatures) {
        val eng = engine ?: return
        val plan = eng.plan(f)
        currentPlan = plan
        lastPersonX = f.body.centerX
        lastDetected = f.body.framing != Framing.UNKNOWN
        // 主方案变化时才重建轮询列表，避免和用户的"换一套"打架
        if (plan.main.id != lastMainId) {
            lastMainId = plan.main.id
            displayStyles = listOf(plan.main) + plan.alternatives
            displayIndex = 0
        }
        if (displayStyles.isEmpty()) displayStyles = listOf(plan.main)
        if (displayIndex >= displayStyles.size) displayIndex = 0
        val shown = displayStyles[displayIndex]

        // 引导层：目标框按主方案站位，人物框对齐变绿
        if (guideVisible) overlay.setActive(true)
        val dir = when {
            f.body.framing == Framing.UNKNOWN -> 0
            f.body.centerX < plan.targetX - 0.08f -> 1
            f.body.centerX > plan.targetX + 0.08f -> -1
            else -> 0
        }
        overlay.update(f.body.centerX, plan.targetX,
            f.body.framing != Framing.UNKNOWN, dir)

        // 方案卡（引擎自动刷新时不碰变焦，只有点选才联动）
        refreshPlanTexts(shown)
        renderPlanStrip()

        // 气泡节流：内容变化且间隔 2.5s 才刷新
        val sig = plan.bubbles.joinToString("|") { it.text }
        val now = System.currentTimeMillis()
        if (sig != lastBubbleSig && now - lastBubbleTime > 2500) {
            lastBubbleSig = sig
            lastBubbleTime = now
            bubbles.clearAll()
            plan.bubbles.forEach { bubbles.showBubble(it.text) }
        }

        renderFilters(plan.filters)
        statusText.text = f.distanceM?.let { "约${"%.1f".format(it)}米" }
            ?: getString(R.string.measuring)

        // v3：诊断指引（独立 try/catch，异常时静默降级，v2 行为不受影响）
        try {
            renderDiagnosis(f)
        } catch (_: Exception) {
        }
    }

    // ---------- v3：诊断指引展示 + 处方执行 ----------

    private fun renderDiagnosis(f: SceneFeatures) {
        val de = diagEngine ?: return
        val result = de.diagnose(f.facts)
        val main = result.main
        if (main == null) {
            currentMainRule = null
            if (diagBox.visibility != View.GONE) diagBox.visibility = View.GONE
            return
        }
        currentMainRule = main
        diagBox.visibility = View.VISIBLE
        val suffix = when (main.rxType) {
            "ZOOM", "ZOOM_STEP" -> "（点此切焦段）"
            "EV" -> "（点此调曝光）"
            "FOCUS_HINT" -> "（点画面中 TA 的脸也可对焦）"
            else -> ""
        }
        diagMain.text = "🧭 ${main.guideText}$suffix"
        if (result.secondary.isEmpty()) {
            diagSecondary.visibility = View.GONE
        } else {
            diagSecondary.visibility = View.VISIBLE
            diagSecondary.text = result.secondary.joinToString("\n") { "· ${it.guideText}" }
        }
        // FOCUS_HINT 类：主指引变化时额外弹一条点按提示气泡（靠 sig 节流防刷屏）
        val sig = main.id + "|" + result.secondary.joinToString(",") { it.id }
        if (sig != lastDiagSig) {
            lastDiagSig = sig
            if (main.rxType == "FOCUS_HINT") {
                bubbles.showBubble("👆 点一下 TA 的脸，对焦和测光都对准脸")
            }
        }
    }

    /** 执行规则处方：复用 v2 已有的变焦/EV 逻辑，绝不另起一套相机控制 */
    private fun executeRuleRx(rule: Rule?) {
        rule ?: return
        try {
            when (rule.rxType) {
                "ZOOM" -> {
                    val target = rule.rxValue?.toFloatOrNull() ?: return
                    if (cameraManager.setZoomRatio(target)) {
                        highlightZoomStop(target)
                    } else {
                        Toast.makeText(this, getString(R.string.not_supported), Toast.LENGTH_SHORT).show()
                    }
                }
                "ZOOM_STEP" -> {
                    val step = rule.rxValue?.toIntOrNull() ?: return
                    if (zoomStops.isEmpty()) return
                    val cur = cameraManager.zoomRatio
                    var idx = 0
                    var best = Float.MAX_VALUE
                    zoomStops.forEachIndexed { i, s ->
                        val d = abs(s - cur)
                        if (d < best) {
                            best = d
                            idx = i
                        }
                    }
                    val ni = (idx + step).coerceIn(0, zoomStops.size - 1)
                    if (ni != idx) onZoomStopTapped(zoomStops[ni])
                }
                "EV" -> {
                    val delta = rule.rxValue?.toIntOrNull() ?: return
                    stepEv(delta)
                }
                "FOCUS_HINT" -> bubbles.showBubble("👆 点一下 TA 的脸，对焦和测光都对准脸")
            }
        } catch (_: Exception) {
        }
    }

    private fun targetXFor(third: String): Float = when {
        third.contains("右三分") -> 0.67f
        third.contains("左三分") -> 0.33f
        third.contains("居中") -> 0.5f
        third.contains("侧三分") -> 0.67f
        else -> 0.5f
    }

    private fun renderFilters(filters: List<FilterInfo>) {
        val sig = filters.joinToString("|") { it.id }
        // 滤镜 chip 始终显示首个推荐滤镜名
        filterChip.text = "滤镜 · ${filters.firstOrNull()?.name ?: getString(R.string.filters)}"
        if (sig == lastFilterSig) return
        lastFilterSig = sig
        filterRow.removeAllViews()
        val density = resources.displayMetrics.density
        for (fi in filters) {
            val tv = TextView(this).apply {
                text = "${fi.name}\n${fi.params}\n${fi.desc}"
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 12f
                background = GradientDrawable().apply {
                    setColor(0x8C1B2A20.toInt())
                    cornerRadius = 18f * density
                    setStroke((1 * density).toInt(), 0x33FFFFFF.toInt())
                }
                val p = (10 * density).toInt()
                setPadding(p, p, p, p)
            }
            val lp = LinearLayout.LayoutParams(
                (150 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = (8 * density).toInt()
            filterRow.addView(tv, lp)
        }
    }

    private fun takePhoto() {
        val capture = cameraManager.imageCapture ?: return
        try {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "旅拍助手")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "trip_${System.currentTimeMillis()}.jpg")
            val opts = ImageCapture.OutputFileOptions.Builder(file).build()
            // 拍照瞬间给一条临场话术
            knowledge?.tips?.randomOrNull()?.let { bubbles.showBubble("📸 ${it.text}") }
            capture.takePicture(
                opts,
                ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        Toast.makeText(this@MainActivity,
                            getString(R.string.saved), Toast.LENGTH_SHORT).show()
                    }

                    override fun onError(exc: ImageCaptureException) {
                        Toast.makeText(this@MainActivity,
                            getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            )
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
        }
    }
}
