package com.c.tripphoto.model

/** 取景分类 */
enum class Framing { FULL, BODY7, HALF, HEAD, UNKNOWN }

data class VisibleParts(
    val head: Boolean = false,
    val shoulders: Boolean = false,
    val hips: Boolean = false,
    val knees: Boolean = false,
    val feet: Boolean = false
)

/** v3：姿态关节点纵坐标（归一化），供事实层判定截断是否压关节 */
data class JointInfo(
    val shoulderY: Float? = null,
    val hipY: Float? = null,
    val kneeY: Float? = null,
    val ankleY: Float? = null,
    val headVisible: Boolean = false
)

data class BodyInfo(
    val framing: Framing = Framing.UNKNOWN,
    val centerX: Float = 0.5f,   // 人物中心水平位置 0..1
    val bodyFrac: Float = 0f,     // 身体纵向占画面高度比例
    val headroom: Float = 0.2f,   // 头顶留白占画面高度比例
    val feetCut: Boolean = false,
    val visible: VisibleParts = VisibleParts(),
    val boxLeft: Float = 0f,
    val boxTop: Float = 0f,
    val boxRight: Float = 0f,
    val boxBottom: Float = 0f,
    val joints: JointInfo = JointInfo() // v3：关节点位置（joint_cut 判定用）
)

data class FaceInfo(
    val detected: Boolean = false,
    val smiling: Float? = null,
    val leftEyeOpen: Float? = null,
    val rightEyeOpen: Float? = null,
    // v3：脸部朝向与框（归一化坐标），供事实层算 face_dir 与脸部亮度采样区
    val headEulerY: Float = 0f,
    val boxLeft: Float = 0f,
    val boxTop: Float = 0f,
    val boxRight: Float = 0f,
    val boxBottom: Float = 0f
)

data class LightInfo(
    val avgLuma: Float = 0.5f,       // 0..1 平均亮度
    val highlightRatio: Float = 0f,   // 高光溢出比
    val shadowRatio: Float = 0f       // 暗部比
)

/**
 * v3 一期：可测事实（对应设计文档《可测事实清单》，是知识库规则唯一可引用的输入）。
 * 原则：测不出就给 null，引用它的规则自动降级不触发——测不出的知识不入库。
 * depthSeparation / sceneType / colorTempBias 为二期预留，一期恒为 null。
 */
data class Facts(
    val subjectCount: Int = 0,
    val subjectCenterX: Float? = null,
    val subjectCenterY: Float? = null,
    val subjectHeightRatio: Float? = null, // 人物高占画面高 → 景别
    val headroomRatio: Float? = null,
    val bottomMargin: Float? = null,
    val thirdPointDist: Float? = null,     // 距最近竖三分线的水平距离（站位是水平维度，纵向由 headroom 管）
    val framing: String = "UNKNOWN",       // Framing 枚举名：FULL/BODY7/HALF/HEAD/UNKNOWN
    val jointCut: String? = null,          // 截断压中的关节：KNEE/WAIST/NECK，null=未压关节
    val faceDir: String? = null,           // LEFT/FRONT/RIGHT（估算）
    val gazeSideSpace: Float? = null,      // 视线方向一侧留白比例
    val tiltDeg: Float = 0f,               // 水平倾斜角（绝对值）
    val lightDir: String? = null,          // FRONT/SIDE/BACK/TOP（低置信粗估）
    val exposureState: String = "NORMAL",  // UNDER/NORMAL/OVER
    val overexposedRatio: Float = 0f,
    val shadowRatio: Float = 0f,
    val backlight: Boolean = false,
    val faceLuma: Float? = null,           // 脸部平均亮度 0..1
    val bgLuma: Float? = null,             // 背景平均亮度 0..1
    val faceBgLumaDiff: Float? = null,     // 脸-背景亮度差（主体突出度代理）
    val bgComplexity: Float? = null,       // 背景复杂度 0..1（粗估，未真机校准）
    val dominantColorCount: Int? = null,   // 主色数量（粗估）
    val goldenHour: Boolean = false,       // 黄金时段（本地时间窗口估算）
    val depthSeparation: Float? = null,    // 二期：深度模型
    val sceneType: String? = null,         // 二期：场景分类
    val colorTempBias: String? = null      // 二期：色温估计
) {
    /** 规则引擎取数值事实；null = 本帧测不出 */
    fun numeric(key: String): Float? = when (key) {
        "subject_count" -> subjectCount.toFloat()
        "subject_center_x" -> subjectCenterX
        "subject_center_y" -> subjectCenterY
        "subject_height_ratio" -> subjectHeightRatio
        "headroom_ratio" -> headroomRatio
        "bottom_margin" -> bottomMargin
        "third_point_dist" -> thirdPointDist
        "gaze_side_space" -> gazeSideSpace
        "tilt_deg" -> tiltDeg
        "overexposed_ratio" -> overexposedRatio
        "shadow_ratio" -> shadowRatio
        "backlight_flag" -> if (backlight) 1f else 0f
        "face_luma" -> faceLuma
        "bg_luma" -> bgLuma
        "face_bg_luma_diff" -> faceBgLumaDiff
        "bg_complexity" -> bgComplexity
        "dominant_color_count" -> dominantColorCount?.toFloat()
        "golden_hour_flag" -> if (goldenHour) 1f else 0f
        "depth_separation" -> depthSeparation
        else -> null
    }

    /** 规则引擎取字符串事实；null = 本帧测不出 */
    fun string(key: String): String? = when (key) {
        "framing" -> framing
        "joint_cut" -> jointCut
        "face_dir" -> faceDir
        "light_dir" -> lightDir
        "exposure_state" -> exposureState
        "scene_type" -> sceneType
        "color_temp_bias" -> colorTempBias
        else -> null
    }
}

/** 单帧综合场景特征 */
data class SceneFeatures(
    val body: BodyInfo = BodyInfo(),
    val face: FaceInfo = FaceInfo(),
    val light: LightInfo = LightInfo(),
    val tiltDeg: Float = 0f,
    val distanceM: Float? = null,
    val zoomRatio: Float = 1f,
    val hour: Int = 12,
    val minute: Int = 0,
    val mlKitOk: Boolean = true,
    val facts: Facts = Facts() // v3：可测事实（诊断引擎输入）
)

/** 拍法模板 */
data class ShootStyle(
    val id: String,
    val name: String,
    val framing: String,
    val third: String,
    val focal: String,
    val zoomHint: String,
    val position: String,
    val params: String,
    val why: String,
    val scene: String,
    val version: Int = 1,
    val zoomRatio: Float = 1f,   // v2：点选方案时实际要切到的变焦比
    val zoomLabel: String = "1x" // v2：方案卡上显示的焦段标签
)

data class FilterInfo(
    val id: String,
    val name: String,
    val params: String,
    val desc: String,
    val scene: String,
    val version: Int = 1
)

data class Tip(val id: String, val text: String, val version: Int = 1)

/**
 * v3：诊断规则 = 一个可判定单元（对应知识库 rules 表一行）。
 * 触发条件 = 条件1 AND 条件2（条件2 可空），条件只能引用 Facts 的事实键。
 * op：GT/GE/LT/LE/EQ/NE 数值比较；EQ/NE/IN 字符串比较（IN 的 threshold 用 | 分隔）；
 *     OUT/BETWEEN 为数值区间（threshold 形如 "lo|hi"）。
 * rxType：ZOOM（rxValue=目标倍率）/ ZOOM_STEP（rxValue=档位步数）/ EV（rxValue=步进数）/
 *         FOCUS_HINT（提示点按对焦）/ NONE。
 */
data class Rule(
    val id: String,
    val category: String,
    val priority: Int, // 越小越优先
    val enabled: Boolean,
    val factKey: String,
    val op: String,
    val threshold: String,
    val factKey2: String? = null,
    val op2: String? = null,
    val threshold2: String? = null,
    val guideText: String,
    val rxType: String? = null,
    val rxValue: String? = null,
    val basis: String = ""
)

data class Knowledge(
    val styles: List<ShootStyle>,
    val filters: List<FilterInfo>,
    val tips: List<Tip>,
    val rules: List<Rule> = emptyList() // v3：诊断规则
)

data class ParamBubble(val text: String, val priority: Int)

data class Plan(
    val main: ShootStyle,
    val alternatives: List<ShootStyle>,
    val bubbles: List<ParamBubble>,
    val filters: List<FilterInfo>,
    val warnings: List<String>,
    val genericMode: Boolean,
    val targetX: Float // 建议站位中心（归一化 x）
)
