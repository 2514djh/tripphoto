package com.c.tripphoto.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs

/** 加速度计横滚角：只取幅度（方向在不同机型可能反转，幅度永远可信） */
class TiltMonitor(context: Context) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    @Volatile var rollDeg: Float = 0f
        private set

    private var sx = 0f
    private var sy = 0f
    private var started = false

    fun start() {
        if (started) return
        val s = accel ?: return
        sm.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
        started = true
    }

    fun stop() {
        if (!started) return
        try {
            sm.unregisterListener(this)
        } catch (_: Exception) {
        }
        started = false
    }

    override fun onSensorChanged(e: SensorEvent) {
        // 低通滤波去抖
        sx = sx * 0.8f + e.values[0] * 0.2f
        sy = sy * 0.8f + e.values[1] * 0.2f
        rollDeg = abs(Math.toDegrees(kotlin.math.atan2(-sx.toDouble(), sy.toDouble())).toFloat())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
