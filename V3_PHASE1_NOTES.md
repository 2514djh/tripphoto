# 旅拍助手 v3 一期交付说明

范围：事实层 + 知识库 rules 表（DB v3）+ 诊断引擎 + UI/处方联动。
规格依据：`~/workspace/goals/apk/files/旅拍助手-v3-设计与知识库框架.md`。
未跑 Gradle 构建（本机内存不足，按任务约束），代码以逐文件自查验收：引用、布局 ID、迁移 SQL、列序、空安全均已核对。

## 1. 改动文件清单

| 文件 | 改动 | 作用 |
|---|---|---|
| `model/Models.kt` | 新增 `Facts`（含 numeric/string 取值器）、`Rule`、`JointInfo`；`BodyInfo` 加 `joints`；`FaceInfo` 加 `headEulerY` + 脸框；`Knowledge` 加 `rules`；`SceneFeatures` 加 `facts` | 事实/规则的数据契约 |
| `vision/FactsExtractor.kt` | **新增** | 事实提取器：一帧采样一次 32×24 正立亮度/色度网格，派生全部可测事实 |
| `vision/Analyzer.kt` | PoseHelper 补关节点 y；FaceHelper 改签名 `(faces, w, h)` 补朝向/脸框；主流程保留 faces 计数并接入 FactsExtractor（独立 try/catch） | 给事实层供数 |
| `data/Db.kt` | DB version 2→3；新增 rules 表；`ruleCount()/getRules()/insertRules()`；`RuleRow` | 数据层 |
| `data/Seeder.kt` | `seedIfNeeded` 对 rules 独立判空补种；`load` 加载 rules；新增 `rules()` 种子（21 条） | 规则播种 |
| `engine/DiagnosisEngine.kt` | **新增** | 规则求值（双条件 AND）+ 迟滞 + 冷却，输出 1 主 + 最多 2 次 |
| `MainActivity.kt` | 新增 diagBox/diagMain/diagSecondary 绑定、diagEngine 初始化、renderDiagnosis、executeRuleRx、主指引卡点击监听 | UI 展示与处方执行 |
| `res/layout/activity_main.xml` | guidePanel 内新增诊断区（diagBox/diagMain/diagSecondary） | UI 结构 |
| `app/build.gradle.kts` | versionCode=3、versionName="3.0" | 版本号 |

未动：AndroidManifest（权限与 INTERNET 剔除原样）、CameraManager、PlanEngine、Overlay、Bubbles、TiltMonitor、strings.xml。无新依赖、无新模型文件、无新权限。

## 2. DB 迁移做法（v2 → v3）

- `KnowledgeDb` 版本 2→3。`onUpgrade` 改为链式：`oldVersion<2` 先跑原 v2 迁移（styles 加变焦列+回填，逻辑原样，仅去掉末尾的 return）；`oldVersion<3` 执行 `CREATE TABLE IF NOT EXISTS rules(...)` 后 return。老表、老数据一律不动。
- v1 用户（DB v1）升级会连续跑完两段迁移。未知更高版本保留原兜底：drop 全部表后 onCreate 重建（rules 已纳入 onCreate 与 drop 清单）。
- rules 列序 = `RuleRow` 字段序 = `getRules` 按列读取的顺序，三者已注释绑定，改表必须同步。
- 播种：`seedIfNeeded` 对 rules 单独判空补种——升级用户 styles 不为空、不会走首次播种分支，靠这条独立判断补上规则。`getRules/ruleCount` 带 try/catch，规则表异常时返回空，诊断静默停用，不影响 v1/v2。

## 3. 每个事实的计算方法与置信度

采样底座：每帧把传感器原图按 rotation 逆变换采样成正立 32×24 网格（亮度 + Cb/Cr），脸/背景/复杂度/主色都从网格算，一帧只算一次。坐标系与 ML Kit 输出（正立）一致。

| 事实 | 计算方法 | 置信度 |
|---|---|---|
| subject_count | max(人脸数, 姿态人数 0/1) | 高（多人姿态 ML Kit 只检一人，靠人脸数补） |
| subject_center_x/y | 姿态关节点包围盒中心 | 高 |
| subject_height_ratio | 包围盒高 / 画面高（即原 bodyFrac） | 高 |
| headroom_ratio | 包围盒顶 y（原 headroom；注意是关节点顶，非头顶发际，略偏小） | 高 |
| bottom_margin | 1 − 包围盒底 y | 高 |
| third_point_dist | 主体中心 x 距最近竖三分线（1/3、2/3）的水平距离。**与设计的偏差**：设计写"距最近三分点"，一期按竖三分线落地——本站位引导本质是水平维度（v1/v2 一贯如此），纵向另有 headroom 管；若按二维点距，站立人像中心 y≈0.5 恒距三分点 ≥0.13，C1 会几乎常驻误报 | 高（口径见左） |
| framing | BodyInfo.framing 枚举名 | 高 |
| joint_cut | 边缘截断判定：颈=肩在、头不在、框贴顶（boxTop<0.03）；膝=膝 y>0.94 且踝不见，或髋在膝不见时用肩-髋段×0.85 估算膝位恰在底边 ±0.05；腰=髋 y>0.90 且膝不见且框贴底。坐姿/遮挡可能误判 | 中（粗估） |
| face_dir | ML Kit headEulerAngleY：>12°→RIGHT、<−12°→LEFT、其余 FRONT | 中（粗估，**正负号需真机校准**，反了只改 FactsExtractor 一处映射） |
| gaze_side_space | 看左取人物框左缘，看右取 1−框右缘 | 中（依赖 face_dir） |
| tilt_deg | 原 TiltMonitor  roll 角绝对值 | 高 |
| light_dir | 逆光→BACK（由 backlight 判定）；脸左右半区亮度差 > 脸均值 45%→SIDE；10–14 点且脸亮度 >0.32→TOP；其余 FRONT；无脸为 null | **低（粗估，只作提示）** |
| exposure_state | 高光溢出比 >8%→OVER；暗部比 >50% 且均亮 <0.22→UNDER；其余 NORMAL | 高 |
| backlight_flag | 背景亮度 >0.55 且背景−脸部 >0.18 | 中高 |
| face_luma / bg_luma | 脸框内网格均值 / 主体框外扩 15% 之外网格均值（0..1） | 高（采样口径内） |
| face_bg_luma_diff | faceLuma − bgLuma | 中高 |
| bg_complexity | 背景格子相邻水平亮度差均值 / 18 归一到 0..1 | **低（未真机校准，P1 阈值 0.35 是估计值）** |
| dominant_color_count | 色度量化 8×8 格，饱和度 <18（Cb/Cr 偏移）不计，占格子 ≥2% 的色格计数，上限 9 | **低（粗估，K1 阈值待校准）** |
| golden_hour_flag | 本地时间 5:30–7:00 或 16:30–18:30 | 中（时间窗口估算，不看实际日出日落） |
| depth_separation / scene_type / color_temp_bias | 二期，一期恒 null，引用规则自动不触发或已禁用 | — |

## 4. 规则处理结果（设计第 5 节共枚举 21 条，文档标题"20 条"系笔误，全数入库）

- **原样启用（15 条）**：C1、C2（双界用 OUT 算子 "0.03|0.28" 一条表达）、C3、C4、C5、C6、L1、L2（处方取 +3 步补脸，剪影选项写进文案由用户手动减）、L3、L4、L5、F2、K1、P2（同一事实双条件 GT −0.08 AND LT 0.08 夹出近零区间）。
- **C6/F2 分工**：C6 只认 joint_cut ∈ {KNEE, NECK}；F2 只认 framing=HALF 且 joint_cut=WAIST。同一帧最多一条关节类报警，不重复。
- **改写后启用（3 条）**：
  - F1：原需 scene_type=风光——一期以 subject_height_ratio<0.25 + 有人近似，二期 scene_type 上线后收紧。
  - F3：原"情绪向场景"以 backlight=1 近似（逆光即氛围场景），景别条件保留 framing=FULL。
  - S3：原 scene=夜景——一期以 exposure_state=UNDER + 有人近似暗光环境，指引语义不变（先保不糊）。
  - P1：原条件含 depth_separation——一期去掉该条件，仅以 bg_complexity>0.35 + 有人触发，处方（切 2x）不变。
- **入库但禁用 enabled=0（3 条）**：K2（color_temp_bias 未实现）、S1（scene_type 未实现）、S2（scene_type+前景检测未实现）。二期事实落地后改 enabled=1 即可启用，条件已按设计预写（S1 用 BETWEEN 算子）。
- **处方映射**：ZOOM=绝对倍率（C3→1.0、F1/F3/P1→2.0）；ZOOM_STEP=变焦档位步数（C6→−1 退一档）；EV=曝光步进数（L2→+3、L4→−3，约 ±1EV，沿用现有 stepEv 的"档"口径）；FOCUS_HINT（L3）点击与新出现时弹点按提示气泡；其余 NONE 只展示文案。设计里 C1 的"引导层高亮三分点"、C4 的"水平线变红"需改 Overlay，一期未做（任务 UI 范围只要求 ZOOM/EV/FOCUS_HINT 联动），记为二期。

## 5. 引擎稳定性机制（DiagnosisEngine）

- 迟滞：连续命中 2 次分析（约 1 秒）才生效。
- 冷却：展示结束（条件消失）后冷却 4 秒不重复推；纯提醒类（priority≥85，如 L5）冷却 60 秒防整段黄金时间刷屏。
- 展示上限：同一规则连续展示 8 秒强制轮换并进冷却，防止长期条件霸占主位。
- 容错：逐条规则 try/catch；阈值解析失败、未知 op 一律判不命中；事实为 null 时引用条件恒不成立。
- 输出节制：priority 升序，1 主 + 最多 2 次，与设计一致。

## 6. 已知风险点

1. **未编译验证**：本机内存不足未跑 Gradle，仅逐文件自查。首次云构建若报错，优先怀疑：FactsExtractor 的 ImageProxy.Plane 类型引用、Seeder 规则行参数个数（已逐行数过 14 个）。
2. **face_dir 正负号**：headEulerAngleY 的左右映射按 ML Kit 常见约定写，真机若发现指引方向反了，改 FactsExtractor.estimateLightDir 上方的 faceDir 映射一处即可。
3. **粗估阈值未校准**：bg_complexity 归一系数（/18）与 P1 阈值 0.35、主色数阈值（K1 ≥5）、light_dir 的 SIDE/TOP 判据都需用设计文档第 6 节的对照集（大师 15 张 + 游客照 15 张）实拍回归后修。
4. **joint_cut 误判面**：坐姿、蹲姿、被遮挡时关节点缺失/位置异常，可能误报 KNEE/WAIST；有迟滞+冷却兜底，且文案为提示级。
5. ** subject_count**：ML Kit 姿态只检一人，多人靠人脸数补；背对镜头多人时人数会偏低，目前无规则强依赖精确人数（只用 GE 1 做"有人"门槛）。
6. **L2 与 F3 可同时命中**（逆光+全身）：L2 优先为主指引、F3 为次指引，属预期互补；若真机觉得吵，可把 F3 priority 调低或加与 L2 的互斥，二期处理。
7. **网格采样与预览方向**：采样按 analysis 帧的 rotation 转正，与 ML Kit 坐标系一致；个别机型 rotation 上报异常时，脸/背景亮度区域会错位 → 相关事实偏差，但有 null 降级与迟滞兜底，不会崩。
