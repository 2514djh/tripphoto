package com.c.tripphoto.camera

import android.content.Context
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CameraManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView,
    analyzer: ImageAnalysis.Analyzer
) {
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile var zoomRatio: Float = 1f
        private set

    var imageCapture: ImageCapture? = null
        private set

    /** 相机绑定成功后回调（主线程），用于生成变焦档位等 */
    var onCameraBound: (() -> Unit)? = null

    private var camera: Camera? = null

    private val imageAnalysis: ImageAnalysis = ImageAnalysis.Builder()
        .setTargetResolution(Size(640, 480))
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
        .also { it.setAnalyzer(analysisExecutor, analyzer) }

    fun start() {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                provider.unbindAll()
                val camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                    imageAnalysis
                )
                this@CameraManager.camera = camera
                camera.cameraInfo.zoomState.observe(lifecycleOwner) { state ->
                    zoomRatio = state?.zoomRatio ?: 1f
                }
                try {
                    onCameraBound?.invoke()
                } catch (_: Exception) {
                }
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(context))
    }

    // ---------- v2：真实相机操控 ----------

    /** 设备变焦范围；取不到时返回 1f..1f */
    fun getZoomRange(): ClosedFloatingPointRange<Float> {
        return try {
            val s = camera?.cameraInfo?.zoomState?.value
            if (s != null) s.minZoomRatio..s.maxZoomRatio else 1f..1f
        } catch (_: Exception) {
            1f..1f
        }
    }

    /** 真实变焦（clamp 到设备范围），成功返回 true */
    fun setZoomRatio(ratio: Float): Boolean {
        return try {
            val cam = camera ?: return false
            val range = getZoomRange()
            val clamped = ratio.coerceIn(range.start, range.endInclusive)
            cam.cameraControl.setZoomRatio(clamped)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isExposureSupported(): Boolean {
        return try {
            camera?.cameraInfo?.exposureState?.isExposureCompensationSupported() ?: false
        } catch (_: Exception) {
            false
        }
    }

    /** 曝光补偿档位范围；不支持时返回 0..0 */
    fun getExposureRange(): IntRange {
        return try {
            val r = camera?.cameraInfo?.exposureState?.exposureCompensationRange
            if (r != null) r.lower..r.upper else 0..0
        } catch (_: Exception) {
            0..0
        }
    }

    /** 真实设置曝光补偿，成功返回 true */
    fun setExposureCompensation(index: Int): Boolean {
        return try {
            val cam = camera ?: return false
            if (!isExposureSupported()) return false
            val range = getExposureRange()
            cam.cameraControl.setExposureCompensationIndex(index.coerceIn(range))
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 点按对焦（x/y 为 PreviewView 内像素坐标），成功返回 true */
    fun tapToFocus(x: Float, y: Float): Boolean {
        return try {
            val cam = camera ?: return false
            val point = previewView.meteringPointFactory.createPoint(x, y)
            val action = FocusMeteringAction.Builder(point).build()
            cam.cameraControl.startFocusAndMetering(action)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun shutdown() {
        try {
            analysisExecutor.shutdown()
        } catch (_: Exception) {
        }
    }
}
