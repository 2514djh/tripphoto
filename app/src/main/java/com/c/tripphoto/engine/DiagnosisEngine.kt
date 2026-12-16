package com.c.tripphoto.engine

import com.c.tripphoto.model.Facts
import com.c.tripphoto.model.Rule

/** 诊断结果：1 条主指引 + 最多 2 条次指引（设计文档的输出节制原则） */
data class DiagnosisResult(
    val main: Rule?,
    val secondary: List<Rule>
)

/**
 * v3 诊断引擎：事实 → 逐条求值知识库规则 → 按 priority 排序输出。
 *
 * 稳定性机制（本类的核心职责）：
 * - 迟滞：同一规则需连续命中 REQUIRED_STREAK 次分析才生效，避免单帧抖动误报。
 * - 冷却：规则展示结束（条件消失或展示超时）后进入冷却期，期内不重复推；
 *   普通规则 COOLDOWN_MS，纯提醒类（priority ≥ REMINDER_PRIORITY）用 REMINDER_COOLDOWN_MS 防刷屏。
 * - 展示上限：同一规则连续展示超过 MAX_DISPLAY_MS 强制轮换出去并进冷却，
 *   避免某个长期存在的条件（如黄金时刻）霸占主指引位。
 * - 容错：每条规则的求值独立 try/catch，一条坏规则（阈值写错等）不能拖垮引擎；
 *   事实为 null 时引用它的条件一律不成立（测不出就不报警）。
 *
 * 线程：仅在主线程调用（MainActivity.onFeatures），内部状态无需加锁。
 */
class DiagnosisEngine(private val rules: List<Rule>) {

    companion object {
        const val REQUIRED_STREAK = 2
        const val COOLDOWN_MS = 4_000L
        const val REMINDER_PRIORITY = 85
        const val REMINDER_COOLDOWN_MS = 60_000L
        const val MAX_DISPLAY_MS = 8_000L
    }

    /** 每条规则的运行状态 */
    private class State {
        var streak: Int = 0
        var displayedSince: Long = -1L // <0 表示当前未在展示
        var cooldownUntil: Long = 0L
    }

    private val states = HashMap<String, State>()

    fun diagnose(facts: Facts, nowMs: Long = System.currentTimeMillis()): DiagnosisResult {
        val candidates = mutableListOf<Rule>()
        for (rule in rules) {
            try {
                val st = states.getOrPut(rule.id) { State() }
                if (!rule.enabled) {
                    st.streak = 0
                    st.displayedSince = -1L
                    continue
                }
                val hit = evaluate(rule, facts)
                if (hit) {
                    st.streak++
                    // 展示超时：强制结束本次展示并进冷却，本轮不再参选
                    if (st.displayedSince >= 0 && nowMs - st.displayedSince > MAX_DISPLAY_MS) {
                        st.displayedSince = -1L
                        st.cooldownUntil = nowMs + cooldownFor(rule)
                    }
                    if (st.streak >= REQUIRED_STREAK && nowMs >= st.cooldownUntil) {
                        candidates += rule
                    }
                } else {
                    // 本次展示结束 → 进冷却（"展示后冷却，不重复推"）
                    if (st.displayedSince >= 0) {
                        st.cooldownUntil = nowMs + cooldownFor(rule)
                    }
                    st.streak = 0
                    st.displayedSince = -1L
                }
            } catch (e: Exception) {
                // 单条坏规则静默跳过
            }
        }
        candidates.sortBy { it.priority }
        val main = candidates.firstOrNull()
        val secondary = candidates.drop(1).take(2)
        // 标记本次被展示的规则（开始计时，超时/消失时进冷却）
        if (main != null) markDisplayed(main, nowMs)
        for (r in secondary) markDisplayed(r, nowMs)
        return DiagnosisResult(main, secondary)
    }

    private fun markDisplayed(rule: Rule, nowMs: Long) {
        val st = states[rule.id] ?: return
        if (st.displayedSince < 0) st.displayedSince = nowMs
    }

    private fun cooldownFor(rule: Rule): Long =
        if (rule.priority >= REMINDER_PRIORITY) REMINDER_COOLDOWN_MS else COOLDOWN_MS

    /** 双条件 AND 求值；条件2 缺失视为无此条件 */
    private fun evaluate(rule: Rule, facts: Facts): Boolean {
        if (!check(rule.factKey, rule.op, rule.threshold, facts)) return false
        val k2 = rule.factKey2 ?: return true
        val op2 = rule.op2 ?: return false
        val t2 = rule.threshold2 ?: return false
        return check(k2, op2, t2, facts)
    }

    private fun check(factKey: String, op: String, threshold: String, facts: Facts): Boolean {
        val num = facts.numeric(factKey)
        if (num != null) {
            return when (op) {
                "GT" -> threshold.toFloatOrNull()?.let { num > it } ?: false
                "GE" -> threshold.toFloatOrNull()?.let { num >= it } ?: false
                "LT" -> threshold.toFloatOrNull()?.let { num < it } ?: false
                "LE" -> threshold.toFloatOrNull()?.let { num <= it } ?: false
                "EQ" -> threshold.toFloatOrNull()?.let { num == it } ?: false
                "NE" -> threshold.toFloatOrNull()?.let { num != it } ?: false
                "OUT" -> {
                    val p = threshold.split("|")
                    val lo = p.getOrNull(0)?.toFloatOrNull()
                    val hi = p.getOrNull(1)?.toFloatOrNull()
                    if (lo == null || hi == null) false else num < lo || num > hi
                }
                "BETWEEN" -> {
                    val p = threshold.split("|")
                    val lo = p.getOrNull(0)?.toFloatOrNull()
                    val hi = p.getOrNull(1)?.toFloatOrNull()
                    if (lo == null || hi == null) false else num in lo..hi
                }
                "IN" -> threshold.split("|").any { it.toFloatOrNull() == num }
                else -> false
            }
        }
        val str = facts.string(factKey) ?: return false
        return when (op) {
            "EQ" -> str == threshold
            "NE" -> str != threshold
            "IN" -> threshold.split("|").contains(str)
            else -> false
        }
    }
}
