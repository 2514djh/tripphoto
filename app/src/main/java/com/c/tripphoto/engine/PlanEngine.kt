package com.c.tripphoto.engine

import com.c.tripphoto.model.FilterInfo
import com.c.tripphoto.model.Framing
import com.c.tripphoto.model.Knowledge
import com.c.tripphoto.model.ParamBubble
import com.c.tripphoto.model.Plan
import com.c.tripphoto.model.SceneFeatures
import com.c.tripphoto.model.ShootStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 确定性规则打分引擎：输出 1 主方案 + 2 备选 + 参数气泡 + 滤镜推荐 + 警告。
 * 无人物 / ML Kit 失效时降级为通用模式，保证不崩、有话可说。
 */
class PlanEngine(private val kb: Knowledge) {

    fun plan(f: SceneFeatures): Plan {
        if (!f.mlKitOk) {
            return genericPlan(f, listOf("识别暂不可用，已切换通用模式"))
        }
        if (f.body.framing == Framing.UNKNOWN) {
            return genericPlan(f, listOf("画面里没检测到人物，通用构图建议"))
        }
        val scored = kb.styles.map { s -> s to score(s, f) }
            .sortedByDescending { it.second }
        val main = scored[0].first
        val alts = scored.drop(1).take(2).map { it.first }
        val bubbles = buildBubbles(f).sortedBy { it.priority }.take(4)
        return Plan(main, alts, bubbles, pickFilters(f), emptyList(), false, targetXFor(main.third))
    }

    private fun score(s: ShootStyle, f: SceneFeatures): Int {
        var sc = 0
        val want = when (s.id) {
            "st1" -> setOf(Framing.BODY7)
            "st2" -> setOf(Framing.FULL)
            "st3" -> setOf(Framing.FULL, Framing.BODY7)
            "st4" -> setOf(Framing.HALF)
            "st5" -> setOf(Framing.FULL, Framing.BODY7)
            "st6" -> setOf(Framing.BODY7)
            "st7" -> setOf(Framing.BODY7, Framing.FULL)
            "st8" -> setOf(Framing.HALF, Framing.BODY7)
            else -> emptySet()
        }
        if (f.body.framing in want) sc += 3
        if (isGolden(f) && s.id == "st7") sc += 4
        if (f.light.avgLuma < 0.15f && s.id == "st8") sc += 4
        val d = f.distanceM
        if (d != null) {
            if (d > 6f && (s.id == "st2" || s.id == "st5")) sc += 2
            if (d < 2.5f && s.id == "st4") sc += 2
        }
        return sc
    }

    private fun buildBubbles(f: SceneFeatures): List<ParamBubble> {
        val out = mutableListOf<ParamBubble>()
        val tilt = abs(f.tiltDeg)
        if (tilt > 2f) out += ParamBubble("手机歪了${tilt.roundToInt()}°，端平一下", 0)

        if (f.body.feetCut) out += ParamBubble("脚被裁掉了，后退半步或镜头下压", 1)
        if (f.body.headroom < 0.03f) {
            out += ParamBubble("头顶太挤了，上抬一点", 1)
        } else if (f.body.headroom > 0.25f) {
            out += ParamBubble("头顶留白太多，下压一点", 1)
        }

        val cx = f.body.centerX
        val onThird = cx in 0.28f..0.38f || cx in 0.62f..0.72f
        if (!onThird) {
            out += if (cx < 0.5f) ParamBubble("人物偏左，往右挪到三分线上", 2)
            else ParamBubble("人物偏右，往左挪到三分线上", 2)
        }

        if (f.light.highlightRatio > 0.08f) out += ParamBubble("高光溢出了，EV-0.7", 2)
        if (f.light.avgLuma < 0.25f) out += ParamBubble("画面太暗，EV+0.7或找找光", 2)

        val le = f.face.leftEyeOpen ?: 1f
        val re = f.face.rightEyeOpen ?: 1f
        if (f.face.detected && (le < 0.4f || re < 0.4f)) {
            out += ParamBubble("她眨眼了，再来一张", 0)
        }
        val sm = f.face.smiling
        if (f.face.detected && sm != null && sm > 0.7f) {
            out += ParamBubble("笑容很好，保持住", 3)
        }

        f.distanceM?.let { d ->
            out += when {
                d < 2f -> ParamBubble("约${fmt(d)}米，太近了后退两步", 3)
                d > 5f -> ParamBubble("约${fmt(d)}米，太远了走近两步", 3)
                else -> ParamBubble("约${fmt(d)}米，距离合适", 3)
            }
        }

        if (f.hour in 10..14) out += ParamBubble("顶光时段，找阴影或让她背对太阳", 3)
        if (isGolden(f)) out += ParamBubble("黄金时刻，试试逆光那套", 3)
        return out
    }

    private fun pickFilters(f: SceneFeatures): List<FilterInfo> {
        val byId = kb.filters.associateBy { it.id }
        val ids = when {
            f.light.avgLuma > 0.55f -> listOf("f1", "f4")
            f.light.avgLuma < 0.22f -> listOf("f3", "f2")
            else -> listOf("f1", "f2")
        }
        return ids.mapNotNull { byId[it] }
    }

    private fun genericPlan(f: SceneFeatures, warnings: List<String>): Plan {
        val g = ShootStyle(
            id = "g0", name = "通用·三分法", framing = "通用", third = "三分法",
            focal = "24mm", zoomHint = "保持1x", position = "端平手机",
            params = "EV按画面", why = "人放在三分线上、手机端平，先保证不歪不糊",
            scene = "通用", version = 1
        )
        val bubbles = mutableListOf<ParamBubble>()
        val tilt = abs(f.tiltDeg)
        if (tilt > 2f) bubbles += ParamBubble("手机歪了${tilt.roundToInt()}°，端平一下", 0)
        if (f.light.highlightRatio > 0.08f) bubbles += ParamBubble("高光溢出了，EV-0.7", 2)
        if (f.light.avgLuma < 0.25f) bubbles += ParamBubble("画面太暗，EV+0.7或找找光", 2)
        bubbles += ParamBubble("把她请进画面，放在三分线上", 1)
        if (f.hour in 10..14) bubbles += ParamBubble("顶光时段，找阴影或让她背对太阳", 3)
        if (isGolden(f)) bubbles += ParamBubble("黄金时刻，试试逆光那套", 3)
        val alts = kb.styles.take(2)
        return Plan(g, alts, bubbles.sortedBy { it.priority }.take(4),
            pickFilters(f), warnings, true, 0.5f)
    }

    private fun isGolden(f: SceneFeatures): Boolean {
        val t = f.hour * 60 + f.minute
        return t in (16 * 60 + 30)..(18 * 60 + 30)
    }

    private fun targetXFor(third: String): Float = when {
        third.contains("右三分") -> 0.67f
        third.contains("左三分") -> 0.33f
        third.contains("居中") -> 0.5f
        third.contains("侧三分") -> 0.67f
        else -> 0.5f
    }

    private fun fmt(d: Float): String = "%.1f".format(d)
}
