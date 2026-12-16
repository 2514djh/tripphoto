package com.c.tripphoto.vision

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.c.tripphoto.model.BodyInfo
import com.c.tripphoto.model.FaceInfo
import com.c.tripphoto.model.Facts
import com.c.tripphoto.model.Framing
import com.c.tripphoto.model.JointInfo
import com.c.tripphoto.model.LightInfo
import com.c.tripphoto.model.SceneFeatures
import com.c.tripphoto.model.VisibleParts
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import com.google.mlkit.vision.pose.PoseLandmark
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * 抽帧分析器：只取最新帧、每 500ms 最多分析一次，后台单线程，绝不阻塞 UI。
 * 所有 ML Kit 调用都有 try/catch + 超时，失败只降级不崩溃。
 */
class FrameAnalyzer(
    private val onResult: (SceneFeatures) -> Unit,
    private val tiltProvider: () -> Float,
    private val zoomProvider: () -> Float
) : ImageAnalysis.Analyzer {

    private val poseDetector by lazy {
        PoseDetection.getClient(
            PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build()
        )
    }
    private val faceDetector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build()
        )
    }

    @Volatile private var lastTime = 0L

    override fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastTime < 500) {
            safeClose(image)
            return
        }
        lastTime = now
        try {
            val mediaImage = image.image
            if (mediaImage == null) {
                safeClose(image)
                return
            }
            val rotation = image.imageInfo.rotationDegrees
            val inputImage = InputImage.fromMediaImage(mediaImage, rotation)
            // landmark 坐标是旋转后的坐标系，宽高也要对应旋转
            val w = image.width
            val h = image.height
            val rw = if (rotation == 90 || rotation == 270) h else w
            val rh = if (rotation == 90 || rotation == 270) w else h

            var body = BodyInfo()
            var face = FaceInfo()
            var faceCount = 0
            var ok = true
            try {
                val pose = Tasks.await(poseDetector.process(inputImage), 1200, TimeUnit.MILLISECONDS)
                body = PoseHelper.extract(pose, rw, rh)
                val faces = Tasks.await(faceDetector.process(inputImage), 1200, TimeUnit.MILLISECONDS)
                faceCount = faces.size
                face = FaceHelper.extract(faces, rw, rh)
            } catch (e: Exception) {
                ok = false
            }

            val light = LightMeter.measure(image)
            val cal = Calendar.getInstance()
            val tiltNow = tiltProvider()
            val zoomNow = zoomProvider()
            // v3：可测事实提取（失败只降级为空事实，绝不影响 v1/v2 主流程）
            val facts = try {
                FactsExtractor.extract(
                    image, rotation, body, face, faceCount, light, tiltNow,
                    cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE)
                )
            } catch (e: Exception) {
                Facts()
            }
            onResult(
                SceneFeatures(
                    body = body,
                    face = face,
                    light = light,
                    tiltDeg = tiltNow,
                    distanceM = DistanceEstimator.estimate(body, zoomNow, rw, rh),
                    zoomRatio = zoomNow,
                    hour = cal.get(Calendar.HOUR_OF_DAY),
                    minute = cal.get(Calendar.MINUTE),
                    mlKitOk = ok,
                    facts = facts
                )
            )
        } catch (e: Exception) {
            // 吞掉，保证不崩
        } finally {
            safeClose(image)
        }
    }

    private fun safeClose(image: ImageProxy) {
        try {
            image.close()
        } catch (_: Exception) {
        }
    }
}

object PoseHelper {
    private val allTypes = listOf(
        PoseLandmark.NOSE, PoseLandmark.LEFT_EYE, PoseLandmark.RIGHT_EYE,
        PoseLandmark.LEFT_EAR, PoseLandmark.RIGHT_EAR,
        PoseLandmark.LEFT_SHOULDER, PoseLandmark.RIGHT_SHOULDER,
        PoseLandmark.LEFT_ELBOW, PoseLandmark.RIGHT_ELBOW,
        PoseLandmark.LEFT_WRIST, PoseLandmark.RIGHT_WRIST,
        PoseLandmark.LEFT_HIP, PoseLandmark.RIGHT_HIP,
        PoseLandmark.LEFT_KNEE, PoseLandmark.RIGHT_KNEE,
        PoseLandmark.LEFT_ANKLE, PoseLandmark.RIGHT_ANKLE
    )

    fun extract(pose: Pose, w: Int, h: Int): BodyInfo {
        if (w <= 0 || h <= 0) return BodyInfo()
        var minX = 1f
        var minY = 1f
        var maxX = 0f
        var maxY = 0f
        var count = 0
        for (t in allTypes) {
            val lm = pose.getPoseLandmark(t) ?: continue
            if (lm.inFrameLikelihood < 0.5f) continue
            val x = (lm.position.x / w).coerceIn(0f, 1f)
            val y = (lm.position.y / h).coerceIn(0f, 1f)
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            count++
        }
        if (count < 4) return BodyInfo()

        fun vis(t: Int) = (pose.getPoseLandmark(t)?.inFrameLikelihood ?: 0f) > 0.5f
        val head = vis(PoseLandmark.NOSE) || vis(PoseLandmark.LEFT_EYE) || vis(PoseLandmark.RIGHT_EYE)
        val shoulders = vis(PoseLandmark.LEFT_SHOULDER) || vis(PoseLandmark.RIGHT_SHOULDER)
        val hips = vis(PoseLandmark.LEFT_HIP) || vis(PoseLandmark.RIGHT_HIP)
        val knees = vis(PoseLandmark.LEFT_KNEE) || vis(PoseLandmark.RIGHT_KNEE)
        val feet = vis(PoseLandmark.LEFT_ANKLE) || vis(PoseLandmark.RIGHT_ANKLE)

        val framing = when {
            head && feet -> Framing.FULL
            knees -> Framing.BODY7
            hips -> Framing.HALF
            head || shoulders -> Framing.HEAD
            else -> Framing.UNKNOWN
        }
        val bodyFrac = (maxY - minY).coerceIn(0f, 1f)
        val headroom = minY.coerceIn(0f, 1f)
        val feetCut = !feet && maxY > 0.97f
        val centerX = ((minX + maxX) / 2f).coerceIn(0f, 1f)

        // v3：关节点纵坐标（左右取均值，单侧可见取单侧），供 joint_cut 判定
        fun jointY(left: Int, right: Int): Float? {
            val ys = listOf(left, right).mapNotNull { t ->
                val lm = pose.getPoseLandmark(t) ?: return@mapNotNull null
                if (lm.inFrameLikelihood > 0.5f) lm.position.y / h else null
            }
            return if (ys.isEmpty()) null else ys.average().toFloat()
        }
        val joints = JointInfo(
            shoulderY = jointY(PoseLandmark.LEFT_SHOULDER, PoseLandmark.RIGHT_SHOULDER),
            hipY = jointY(PoseLandmark.LEFT_HIP, PoseLandmark.RIGHT_HIP),
            kneeY = jointY(PoseLandmark.LEFT_KNEE, PoseLandmark.RIGHT_KNEE),
            ankleY = jointY(PoseLandmark.LEFT_ANKLE, PoseLandmark.RIGHT_ANKLE),
            headVisible = head
        )
        return BodyInfo(
            framing, centerX, bodyFrac, headroom, feetCut,
            VisibleParts(head, shoulders, hips, knees, feet),
            minX, minY, maxX, maxY, joints
        )
    }
}

object FaceHelper {
    /** w/h 为旋转后（正立）坐标系尺寸，与 PoseHelper 一致；框坐标归一化到 0..1 */
    fun extract(faces: List<Face>, w: Int, h: Int): FaceInfo {
        val f = faces.firstOrNull() ?: return FaceInfo()
        val bb = f.boundingBox
        return FaceInfo(
            detected = true,
            smiling = f.smilingProbability,
            leftEyeOpen = f.leftEyeOpenProbability,
            rightEyeOpen = f.rightEyeOpenProbability,
            headEulerY = f.headEulerAngleY,
            boxLeft = if (w > 0) (bb.left.toFloat() / w).coerceIn(0f, 1f) else 0f,
            boxTop = if (h > 0) (bb.top.toFloat() / h).coerceIn(0f, 1f) else 0f,
            boxRight = if (w > 0) (bb.right.toFloat() / w).coerceIn(0f, 1f) else 0f,
            boxBottom = if (h > 0) (bb.bottom.toFloat() / h).coerceIn(0f, 1f) else 0f
        )
    }
}

object LightMeter {
    /** Y 平面采样直方图：平均亮度 / 高光溢出比 / 暗部比 */
    fun measure(image: ImageProxy): LightInfo {
        return try {
            val plane = image.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val w = image.width
            val h = image.height
            var sum = 0L
            var n = 0L
            var hi = 0L
            var lo = 0L
            var y = 0
            while (y < h) {
                var x = 0
                val base = y * rowStride
                while (x < w) {
                    val v = buf.get(base + x).toInt() and 0xFF
                    sum += v
                    n++
                    if (v > 235) hi++
                    if (v < 30) lo++
                    x += 8
                }
                y += 8
            }
            if (n == 0L) return LightInfo()
            LightInfo(
                avgLuma = sum.toFloat() / n / 255f,
                highlightRatio = hi.toFloat() / n,
                shadowRatio = lo.toFloat() / n
            )
        } catch (e: Exception) {
            LightInfo()
        }
    }
}

object DistanceEstimator {
    /**
     * 针孔模型估算：distance = 实际高度 × 等效焦距(px) / 像素高度。
     * 1x 按 24mm 等效计。诚实原则：界面一律标"约"，误差两成。
     */
    fun estimate(body: BodyInfo, zoomRatio: Float, w: Int, h: Int): Float? {
        if (body.framing == Framing.UNKNOWN || body.bodyFrac < 0.05f) return null
        val equivFocal = 24f * zoomRatio
        val focalPx = equivFocal / 36f * w
        val bodyPx = body.bodyFrac * h
        if (bodyPx <= 0f) return null
        val realH = when (body.framing) {
            Framing.FULL -> 1.65f
            Framing.BODY7 -> 1.25f
            Framing.HALF -> 0.9f
            else -> 0.6f
        }
        return (realH * focalPx / bodyPx).coerceIn(0.5f, 30f)
    }
}
