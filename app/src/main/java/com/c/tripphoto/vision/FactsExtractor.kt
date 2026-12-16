package com.c.tripphoto.vision

import androidx.camera.core.ImageProxy
import com.c.tripphoto.model.BodyInfo
import com.c.tripphoto.model.FaceInfo
import com.c.tripphoto.model.Facts
import com.c.tripphoto.model.Framing
import com.c.tripphoto.model.LightInfo
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * v3 事实提取器：把一帧 + ML Kit 结果换算成设计文档《可测事实清单》的结构化事实。
 *
 * 做法：一帧只采样一次 32×24 的正立（已按 rotation 转正）亮度/色度网格，
 * 脸部亮度、背景亮度、背景复杂度、主色数全部从这张小网格算，成本可忽略。
 * 采样失败（机型平面格式异常等）只让相关事实变 null，引用它们的规则自动不触发。
 * 标注粗估的事实（light_dir / bg_complexity / dominant_color_count / face_dir）
 * 阈值未经真机校准，只做提示级判断，配合引擎迟滞+冷却避免抖动误报。
 */
object FactsExtractor {

    private const val COLS = 32
    private const val ROWS = 24

    /** 正立坐标系小网格：luma 0..255；chroma 为 Cb/Cr 原始值（中性≈128），无色度时为 null */
    private class Grid(
        val luma: FloatArray,
        val chromaU: FloatArray?,
        val chromaV: FloatArray?
    )

    fun extract(
        image: ImageProxy,
        rotation: Int,
        body: BodyInfo,
        face: FaceInfo,
        faceCount: Int,
        light: LightInfo,
        tiltDeg: Float,
        hour: Int,
        minute: Int
    ): Facts {
        // ---- 基础事实（来自检测框/关节点，不依赖图像采样） ----
        val hasSubject = body.framing != Framing.UNKNOWN
        val poseCount = if (body.boxRight > 0f) 1 else 0
        val subjectCount = max(faceCount, poseCount)
        val centerX = if (hasSubject) body.centerX else null
        val centerY = if (hasSubject) (body.boxTop + body.boxBottom) / 2f else null
        val heightRatio = if (hasSubject) body.bodyFrac else null
        val headroom = if (hasSubject) body.headroom else null
        val bottomMargin = if (hasSubject) (1f - body.boxBottom).coerceIn(0f, 1f) else null
        // 站位是水平维度：距最近竖三分线（1/3、2/3）的水平距离；纵向留白由 headroom 管
        val thirdDist = if (hasSubject) {
            minOf(abs(body.centerX - 1f / 3f), abs(body.centerX - 2f / 3f))
        } else null
        val jointCut = computeJointCut(body)

        // 脸部朝向：headEulerAngleY 超过 ±12° 判为侧脸（粗估，正负号需真机校准）
        val faceDir = if (!face.detected) null else when {
            face.headEulerY > 12f -> "RIGHT"
            face.headEulerY < -12f -> "LEFT"
            else -> "FRONT"
        }
        val gazeSpace = if (hasSubject) when (faceDir) {
            "LEFT" -> body.boxLeft
            "RIGHT" -> 1f - body.boxRight
            else -> null
        } else null

        // ---- 图像采样事实（网格） ----
        val grid = try {
            buildGrid(image, rotation)
        } catch (e: Exception) {
            null
        }
        var faceLuma: Float? = null
        var faceLeftLuma: Float? = null
        var faceRightLuma: Float? = null
        var bgLuma: Float? = null
        var bgComplexity: Float? = null
        var colorCount: Int? = null
        if (grid != null) {
            try {
                if (face.detected) {
                    faceLuma = regionMean(grid, face.boxLeft, face.boxTop, face.boxRight, face.boxBottom)
                    val midX = (face.boxLeft + face.boxRight) / 2f
                    faceLeftLuma = regionMean(grid, face.boxLeft, face.boxTop, midX, face.boxBottom)
                    faceRightLuma = regionMean(grid, midX, face.boxTop, face.boxRight, face.boxBottom)
                }
                // 背景 = 主体框外（主体框外扩 15% 再取补集）；无主体时取全图
                val sx0: Float
                val sy0: Float
                val sx1: Float
                val sy1: Float
                if (hasSubject) {
                    val mx = (body.boxRight - body.boxLeft) * 0.15f
                    val my = (body.boxBottom - body.boxTop) * 0.15f
                    sx0 = (body.boxLeft - mx).coerceIn(0f, 1f)
                    sy0 = (body.boxTop - my).coerceIn(0f, 1f)
                    sx1 = (body.boxRight + mx).coerceIn(0f, 1f)
                    sy1 = (body.boxBottom + my).coerceIn(0f, 1f)
                } else {
                    sx0 = 2f; sy0 = 2f; sx1 = 2f; sy1 = 2f // 空框 → 全部格子都是"框外"
                }
                bgLuma = regionMeanOutside(grid, sx0, sy0, sx1, sy1)
                bgComplexity = backgroundComplexity(grid, sx0, sy0, sx1, sy1)
                colorCount = dominantColors(grid)
            } catch (e: Exception) {
                // 采样派生失败：保持已算出的部分，其余为 null
            }
        }

        // ---- 派生事实 ----
        val backlight = faceLuma != null && bgLuma != null &&
            bgLuma > 0.55f && (bgLuma - faceLuma) > 0.18f
        val lumaDiff = if (faceLuma != null && bgLuma != null) faceLuma - bgLuma else null
        val lightDir = estimateLightDir(faceLuma, faceLeftLuma, faceRightLuma, backlight, hour)
        val exposure = when {
            light.highlightRatio > 0.08f -> "OVER"
            light.shadowRatio > 0.5f && light.avgLuma < 0.22f -> "UNDER"
            else -> "NORMAL"
        }
        val t = hour * 60 + minute
        val golden = t in (5 * 60 + 30)..(7 * 60) || t in (16 * 60 + 30)..(18 * 60 + 30)

        return Facts(
            subjectCount = subjectCount,
            subjectCenterX = centerX,
            subjectCenterY = centerY,
            subjectHeightRatio = heightRatio,
            headroomRatio = headroom,
            bottomMargin = bottomMargin,
            thirdPointDist = thirdDist,
            framing = body.framing.name,
            jointCut = jointCut,
            faceDir = faceDir,
            gazeSideSpace = gazeSpace,
            tiltDeg = tiltDeg,
            lightDir = lightDir,
            exposureState = exposure,
            overexposedRatio = light.highlightRatio,
            shadowRatio = light.shadowRatio,
            backlight = backlight,
            faceLuma = faceLuma,
            bgLuma = bgLuma,
            faceBgLumaDiff = lumaDiff,
            bgComplexity = bgComplexity,
            dominantColorCount = colorCount,
            goldenHour = golden
            // depthSeparation / sceneType / colorTempBias：二期，一期恒 null
        )
    }

    /**
     * 截断压关节判定（粗估）：只看画面上/下边缘的截断。
     * - 颈：肩在、头不在、人物框贴顶边。
     * - 膝：膝关节点贴底边且踝不见；或髋在、膝不见，用肩-髋段长估算膝位恰在底边附近。
     * - 腰（胯）：髋贴底边且膝不见（截断紧贴腰胯线），供 F2 使用；C6 只认 KNEE/NECK，两者分工不重复。
     * 坐姿/遮挡时可能误判，属提示级事实。
     */
    private fun computeJointCut(body: BodyInfo): String? {
        return try {
            val j = body.joints
            if (j.shoulderY != null && !j.headVisible && body.boxTop < 0.03f) return "NECK"
            // 底部截断的前提：踝不可见且人物框贴近底边
            if (j.ankleY != null || body.boxBottom <= 0.95f) return null
            val hipY = j.hipY
            val kneeY = j.kneeY
            if (kneeY != null && kneeY > 0.94f) return "KNEE"
            if (hipY != null && kneeY == null) {
                val shoulderY = j.shoulderY
                if (shoulderY != null) {
                    val torso = hipY - shoulderY // 肩-髋段 ≈ 全高 30%
                    if (torso > 0.03f) {
                        val kneeEst = hipY + torso * 0.85f // 大腿 ≈ 肩髋距的 0.85 倍
                        if (abs(kneeEst - 1.0f) < 0.05f) return "KNEE"
                    }
                }
                if (hipY > 0.90f) return "WAIST"
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 光线方向粗估（低置信）：
     * 逆光由 backlight 判定；侧光看脸左右半区亮度差；顶光用"正午时段 + 脸够亮"近似；其余为顺光。
     */
    private fun estimateLightDir(
        faceLuma: Float?,
        faceLeft: Float?,
        faceRight: Float?,
        backlight: Boolean,
        hour: Int
    ): String? {
        if (faceLuma == null) return null
        if (backlight) return "BACK"
        if (faceLeft != null && faceRight != null) {
            val base = max(faceLuma, 0.05f)
            if (abs(faceLeft - faceRight) / base > 0.45f) return "SIDE"
        }
        if (hour in 10..14 && faceLuma > 0.32f) return "TOP"
        return "FRONT"
    }

    // ---------- 网格采样 ----------

    /** 把传感器原图按 rotation 转正后采样成 COLS×ROWS 小网格（正立坐标与 ML Kit 输出一致） */
    private fun buildGrid(image: ImageProxy, rotation: Int): Grid? {
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0 || image.planes.isEmpty()) return null
        val rw = if (rotation == 90 || rotation == 270) h else w
        val rh = if (rotation == 90 || rotation == 270) w else h
        val yPlane = image.planes[0]
        val yBuf = yPlane.buffer
        val yStride = yPlane.rowStride
        val uPlane = if (image.planes.size > 1) image.planes[1] else null
        val vPlane = if (image.planes.size > 2) image.planes[2] else null
        val luma = FloatArray(COLS * ROWS)
        val cu = FloatArray(COLS * ROWS) { 128f }
        val cv = FloatArray(COLS * ROWS) { 128f }
        var hasChroma = uPlane != null && vPlane != null
        for (r in 0 until ROWS) {
            for (c in 0 until COLS) {
                val ux = ((c + 0.5f) / COLS) * (rw - 1)
                val uy = ((r + 0.5f) / ROWS) * (rh - 1)
                // 正立像素坐标 → 传感器原图坐标（rotation 的逆变换）
                val px: Int
                val py: Int
                when (rotation) {
                    90 -> {
                        px = uy.roundToInt()
                        py = (h - 1) - ux.roundToInt()
                    }
                    180 -> {
                        px = (w - 1) - ux.roundToInt()
                        py = (h - 1) - uy.roundToInt()
                    }
                    270 -> {
                        px = (w - 1) - uy.roundToInt()
                        py = ux.roundToInt()
                    }
                    else -> {
                        px = ux.roundToInt()
                        py = uy.roundToInt()
                    }
                }
                val x = px.coerceIn(0, w - 1)
                val y = py.coerceIn(0, h - 1)
                val idx = r * COLS + c
                luma[idx] = (yBuf.get(y * yStride + x).toInt() and 0xFF).toFloat()
                if (hasChroma) {
                    try {
                        cu[idx] = sampleChroma(uPlane!!, x, y)
                        cv[idx] = sampleChroma(vPlane!!, x, y)
                    } catch (e: Exception) {
                        hasChroma = false
                    }
                }
            }
        }
        return Grid(luma, if (hasChroma) cu else null, if (hasChroma) cv else null)
    }

    /** 色度平面多为半分辨率 + 可能隔行（pixelStride=2），按平面自身步长取样 */
    private fun sampleChroma(plane: ImageProxy.PlaneProxy, x: Int, y: Int): Float {
        val cx = x / 2
        val cy = y / 2
        val idx = cy * plane.rowStride + cx * plane.pixelStride
        return (plane.buffer.get(idx).toInt() and 0xFF).toFloat()
    }

    private fun cellIn(cx: Float, cy: Float, x0: Float, y0: Float, x1: Float, y1: Float): Boolean =
        cx >= x0 && cx <= x1 && cy >= y0 && cy <= y1

    /** 归一化矩形区域内的平均亮度（0..1），区域内无格子时返回 null */
    private fun regionMean(g: Grid, x0: Float, y0: Float, x1: Float, y1: Float): Float? {
        var sum = 0f
        var n = 0
        for (r in 0 until ROWS) {
            for (c in 0 until COLS) {
                val cu = (c + 0.5f) / COLS
                val cv = (r + 0.5f) / ROWS
                if (cellIn(cu, cv, x0, y0, x1, y1)) {
                    sum += g.luma[r * COLS + c]
                    n++
                }
            }
        }
        return if (n > 0) sum / n / 255f else null
    }

    /** 矩形之外的平均亮度（背景亮度） */
    private fun regionMeanOutside(g: Grid, x0: Float, y0: Float, x1: Float, y1: Float): Float? {
        var sum = 0f
        var n = 0
        for (r in 0 until ROWS) {
            for (c in 0 until COLS) {
                val cu = (c + 0.5f) / COLS
                val cv = (r + 0.5f) / ROWS
                if (!cellIn(cu, cv, x0, y0, x1, y1)) {
                    sum += g.luma[r * COLS + c]
                    n++
                }
            }
        }
        return if (n > 0) sum / n / 255f else null
    }

    /**
     * 背景复杂度：背景格子的平均水平梯度（亮度差），映射到 0..1。
     * 平滑背景（天空/墙面）相邻差约 1–3，杂乱背景（树叶/人群）约 8–20（0..255 尺度），除以 18 归一。
     * 未真机校准，阈值需实拍回归后修。
     */
    private fun backgroundComplexity(g: Grid, x0: Float, y0: Float, x1: Float, y1: Float): Float? {
        var sum = 0f
        var n = 0
        for (r in 0 until ROWS) {
            for (c in 0 until COLS - 1) {
                val cu = (c + 0.5f) / COLS
                val cv = (r + 0.5f) / ROWS
                val cu2 = (c + 1.5f) / COLS
                if (!cellIn(cu, cv, x0, y0, x1, y1) && !cellIn(cu2, cv, x0, y0, x1, y1)) {
                    sum += abs(g.luma[r * COLS + c + 1] - g.luma[r * COLS + c])
                    n++
                }
            }
        }
        if (n == 0) return null
        return (sum / n / 18f).coerceIn(0f, 1f)
    }

    /**
     * 主色数量（粗估）：把每格色度量化到 8×8 色度格，近灰（饱和度低）的格子不计；
     * 占全部格子 ≥2% 的色度格计为一个主色。无色度数据时返回 null。
     */
    private fun dominantColors(g: Grid): Int? {
        val u = g.chromaU ?: return null
        val v = g.chromaV ?: return null
        val bins = HashMap<Int, Int>()
        var total = 0
        for (i in u.indices) {
            val du = u[i] - 128f
            val dv = v[i] - 128f
            if (du * du + dv * dv < 18f * 18f) continue // 近灰不计色
            val bu = ((du + 128f) / 32f).toInt().coerceIn(0, 7)
            val bv = ((dv + 128f) / 32f).toInt().coerceIn(0, 7)
            val key = bu * 8 + bv
            bins[key] = (bins[key] ?: 0) + 1
            total++
        }
        if (total == 0) return 0
        val minCells = max(2, (COLS * ROWS * 0.02f).roundToInt())
        return bins.values.count { it >= minCells }.coerceAtMost(9)
    }
}
