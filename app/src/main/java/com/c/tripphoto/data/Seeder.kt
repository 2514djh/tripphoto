package com.c.tripphoto.data

import com.c.tripphoto.model.FilterInfo
import com.c.tripphoto.model.Knowledge
import com.c.tripphoto.model.Rule
import com.c.tripphoto.model.ShootStyle
import com.c.tripphoto.model.Tip

/** 首次启动写入本地摄影知识库（版本化：version 字段） */
object KnowledgeSeeder {

    fun seedIfNeeded(db: KnowledgeDb) {
        if (db.styleCount() == 0) {
            db.insertStyles(styles())
            db.insertFilters(filters())
            db.insertTips(tips())
        }
        // v3：规则表是 v3 才有的，升级用户的库里也没有，独立判空补种
        if (db.ruleCount() == 0) {
            db.insertRules(rules())
        }
    }

    fun load(db: KnowledgeDb): Knowledge {
        return Knowledge(
            styles = db.getStyles().map {
                ShootStyle(it.id, it.name, it.framing, it.third, it.focal, it.zoomHint,
                    it.position, it.params, it.why, it.scene, it.version,
                    zoomRatio = it.zoomRatio, zoomLabel = it.zoomLabel)
            },
            filters = db.getFilters().map {
                FilterInfo(it.id, it.name, it.params, it.desc, it.scene, it.version)
            },
            tips = db.getTips().map { Tip(it.id, it.text, it.version) },
            rules = db.getRules().map {
                Rule(it.id, it.category, it.priority, it.enabled == 1,
                    it.factKey, it.op, it.threshold, it.factKey2, it.op2, it.threshold2,
                    it.guideText, it.rxType, it.rxValue, it.basis)
            }
        )
    }

    private fun styles() = listOf(
        StyleRow("st1", "七分身·右三分", "七分身（膝盖以上入镜）", "右三分线",
            "48mm", "切到2x", "机位与腰同高", "EV±0",
            "人物在右、左侧留白给风景", "旅行风光人像", 2, 2.0f, "2x"),
        StyleRow("st2", "全身·左三分", "全身（头到脚全入镜、脚下留一拳）", "左三分线",
            "24mm", "保持1x", "蹲下半步略上仰", "EV+0.3",
            "人小景大交代环境", "古镇草原海边", 2, 1.0f, "1x"),
        StyleRow("st3", "九分身·对称", "九分身", "居中（头顶贴上三分线）",
            "35mm", "保持1x", "正对端平", "EV±0",
            "对称背景用人压中轴", "门洞/桥/胡同", 2, 1.0f, "1x"),
        StyleRow("st4", "半身·右三分", "半身（腰部以上、头顶留白一拳）", "右三分线",
            "70mm", "切到3x", "后退两步拉长焦", "人像模式 EV-0.3",
            "长焦压缩虚化杂乱背景", "街头市集", 2, 3.0f, "3x"),
        StyleRow("st5", "背影·视线留白", "全身/七分身", "左三分点",
            "35mm", "保持1x", "与人物同高", "EV按背景",
            "人物看向右侧大留白", "山海日落", 2, 1.0f, "1x"),
        StyleRow("st6", "坐姿·低机位", "七分身", "右三分线",
            "28mm", "保持1x", "蹲下略上仰", "EV+0.3",
            "低机位拉长腿背景干净", "台阶草地咖啡馆", 2, 1.0f, "1x"),
        StyleRow("st7", "逆光·轮廓光", "七分身/全身", "侧三分线",
            "48mm", "切到2x", "太阳在人物身后", "EV-0.7~-1，点测人物",
            "压暗背景勾金边发丝", "日落逆光", 2, 2.0f, "2x"),
        StyleRow("st8", "夜景·人像", "半身/七分身", "右三分线",
            "35mm", "保持1x夜景模式", "端稳找支撑", "EV+0.3，提醒人别动2秒",
            "先保证不糊", "夜景灯光", 2, 1.0f, "1x")
    )

    private fun filters() = listOf(
        FilterRow("f1", "暖阳胶片", "色温+800K 饱和+10 对比-5",
            "阳光充足暖调健康肤色", "晴天外景", 1),
        FilterRow("f2", "清新日系", "色温+300K 饱和-5 对比-10 高光-20",
            "通透干净", "阴天室内", 1),
        FilterRow("f3", "暗调情绪", "曝光-0.5 饱和-15 对比+10",
            "电影感", "夜景雨天", 1),
        FilterRow("f4", "糖果高饱和", "饱和+20",
            "鲜艳活泼", "花海市集", 1)
    )

    private fun tips() = listOf(
        TipRow("t1", "下巴微收", 1),
        TipRow("t2", "手没处放就扶帽子/抱包", 1),
        TipRow("t3", "走两步抓拍一张", 1),
        TipRow("t4", "肩膀放松别耸肩", 1),
        TipRow("t5", "看向远方再回头", 1),
        TipRow("t6", "笑不出来就抿嘴想开心的事", 1)
    )

    /**
     * v3 诊断规则：设计文档第 5 节全部条目（文档标题写 20 条，实际枚举 21 条，全数写入）。
     * 触发条件只允许引用 Facts 已实现的事实键；引用二期事实（scene_type/color_temp_bias）的
     * K2、S1、S2 先入库但 enabled=0，二期事实落地后改 enabled 即可启用。
     * S3、F1、P1 按一期可测事实改写了近似条件（见各自 basis 与 V3_PHASE1_NOTES.md）。
     * priority 越小越优先：10–20 画面硬伤，25–48 明确问题，50–70 构图优化，90 纯提醒。
     */
    private fun rules() = listOf(
        // ---- 构图类 C ----
        RuleRow("C1", "C", 50, 1, "third_point_dist", "GT", "0.12", "subject_count", "GE", "1",
            "让 TA 站到三分线交叉点上，画面更稳、更耐看", "NONE", null,
            "三分法：主体置于三分线是人像构图基本功"),
        RuleRow("C2", "C", 58, 1, "headroom_ratio", "OUT", "0.03|0.28", "subject_count", "GE", "1",
            "头顶留白不合适：太多显空、太少显挤，手机抬高或压低一点", "NONE", null,
            "头顶留白以约一拳为宜，过多压主体、过少显局促"),
        RuleRow("C3", "C", 15, 1, "framing", "EQ", "FULL", "bottom_margin", "LT", "0.02",
            "脚快贴到画面边了，往后退一步，或点此切回 1x 留出空隙", "ZOOM", "1.0",
            "全身照脚下要留空隙，贴边显局促且容易切脚"),
        RuleRow("C4", "C", 12, 1, "tilt_deg", "GT", "2.0", null, null, null,
            "画面歪了，端平手机再拍", "NONE", null,
            "水平倾斜超过约 2° 人眼即可察觉，地平线与建筑线条须端正"),
        RuleRow("C5", "C", 55, 1, "face_dir", "IN", "LEFT|RIGHT", "gaze_side_space", "LT", "0.15",
            "TA 看的方向留白太少，往反方向挪一点机位", "NONE", null,
            "视线留白：人物注视方向应留出空间，画面才透气"),
        RuleRow("C6", "C", 18, 1, "joint_cut", "IN", "KNEE|NECK", null, null, null,
            "别卡在关节处截断：点此退一档全进来，或再走近一点", "ZOOM_STEP", "-1",
            "截断避开关节是人像构图通则；与 F2 分工：C6 管膝/颈，F2 管半身腰胯，避免重复报警"),
        // ---- 光线类 L ----
        RuleRow("L1", "L", 45, 1, "light_dir", "EQ", "TOP", "framing", "IN", "HALF|HEAD",
            "现在是顶光，眼窝和鼻下会有阴影：让 TA 往阴影边挪，或转身找侧光", "NONE", null,
            "顶光在人脸形成深眼窝阴影，半身/近景尤忌（light_dir 为低置信粗估，只作提示）"),
        RuleRow("L2", "L", 25, 1, "backlight_flag", "EQ", "1", null, null, null,
            "逆光了：点此给脸补一档曝光；想拍剪影就手动把 EV 减下来", "EV", "+3",
            "逆光人像二选一：补脸曝光或压暗成剪影，不能两头不到岸"),
        RuleRow("L3", "L", 30, 1, "face_luma", "LT", "0.30", "backlight_flag", "EQ", "0",
            "脸太暗了，点一下 TA 的脸对焦测光，脸会亮起来", "FOCUS_HINT", null,
            "点测光对准脸部是人像曝光基本功，脸暗先查测光点"),
        RuleRow("L4", "L", 10, 1, "exposure_state", "EQ", "OVER", null, null, null,
            "画面过曝了，点此降一档曝光", "EV", "-3",
            "高光溢出超过约 8% 即明显死白，人像先保高光"),
        RuleRow("L5", "L", 90, 1, "golden_hour_flag", "EQ", "1", null, null, null,
            "现在是黄金时刻，光线最出片，抓紧拍", "NONE", null,
            "日出后/日落前约一小时光线柔和带暖调，是外景人像最佳窗口（本地时间估算）"),
        // ---- 景别类 F ----
        RuleRow("F1", "F", 40, 1, "subject_height_ratio", "LT", "0.25", "subject_count", "GE", "1",
            "人太小了：走近一点，或点此切 2x 把人拉大", "ZOOM", "2.0",
            "环境人像主体过小会被风景淹没；原设计需 scene_type 判风光场景，二期收紧，一期以人物占比近似"),
        RuleRow("F2", "F", 35, 1, "framing", "EQ", "HALF", "joint_cut", "EQ", "WAIST",
            "半身截断卡在腰胯了：镜头略抬或略压，让截断落在腰上或胸下", "NONE", null,
            "半身构图截断应避开腰胯关节线；与 C6 分工见 C6"),
        RuleRow("F3", "F", 60, 1, "backlight_flag", "EQ", "1", "framing", "EQ", "FULL",
            "逆光氛围感拉满：再近一点，点此切 2x 拍近景更出情绪", "ZOOM", "2.0",
            "逆光情绪向拍法宜用近景收紧画面；原设计的情绪场景一期以逆光近似"),
        // ---- 色彩类 K ----
        RuleRow("K1", "K", 65, 1, "dominant_color_count", "GE", "5", null, null, null,
            "画面颜色太杂，换个角度让背景颜色干净一点", "NONE", null,
            "画面主色宜控制在 3–4 个以内，色多则乱（主色数为粗估，阈值待真机校准）"),
        RuleRow("K2", "K", 80, 0, "color_temp_bias", "EQ", "WARM", null, null, null,
            "画面偏色了（占位：一期未实现色温估计，二期启用）", "NONE", null,
            "color_temp_bias 一期未落地，本条先入库禁用，二期补事实后改 enabled=1 启用"),
        // ---- 场景手法类 S ----
        RuleRow("S1", "S", 55, 0, "scene_type", "EQ", "WATER", "subject_center_x", "BETWEEN", "0.42|0.58",
            "水边人像：人站三分线、天空多留白，画面更透气（占位：二期 scene_type 上线后启用）", "NONE", null,
            "依赖 scene_type，一期未实现，本条先入库禁用"),
        RuleRow("S2", "S", 55, 0, "scene_type", "EQ", "MOUNTAIN", null, null, null,
            "山景加个前景（树/栏杆/路）画面就有层次（占位：二期 scene_type 上线后启用）", "NONE", null,
            "依赖 scene_type 与前景元素检测，一期未实现，本条先入库禁用"),
        RuleRow("S3", "S", 70, 1, "exposure_state", "EQ", "UNDER", "subject_count", "GE", "1",
            "光线很暗：手机找个地方靠稳，让 TA 别动 2 秒，先保证不糊", "NONE", null,
            "原设计为夜景场景，一期以整体欠曝近似暗光环境；暗光下先保清晰再谈构图"),
        // ---- 问题处方类 P ----
        RuleRow("P1", "P", 48, 1, "bg_complexity", "GT", "0.35", "subject_count", "GE", "1",
            "背景太乱了：点此切长焦虚化背景，或换个角度避开杂物", "ZOOM", "2.0",
            "背景杂乱的处方是长焦虚化或换角度；原设计含 depth_separation 条件，一期以背景复杂度近似（阈值待真机校准）"),
        RuleRow("P2", "P", 52, 1, "face_bg_luma_diff", "GT", "-0.08", "face_bg_luma_diff", "LT", "0.08",
            "人和背景亮度太接近、融在一起了：换个反差大的背景，或让 TA 挪到光里", "NONE", null,
            "主体与背景需有明暗或色彩反差才能跳出来（同一事实双条件夹出接近 0 的区间）")
    )
}
