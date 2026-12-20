package com.deniscerri.ytdl.vault

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * Lightweight on-device Snatch / Theft Detection Lock for Private Vault.
 *
 * Activates ONLY while the Vault is unlocked and unregisters all sensor listeners the instant
 * the Vault locks. Never touches the camera or network.
 *
 * Requires a 2-signal match to prevent false locks during normal walking/bus bumps:
 * - Stage 1 (Sudden Yank): Linear acceleration spike > threshold (Balanced: 20.5 m/s², Strict: 15.0 m/s²)
 * - Stage 2 (Rapid Twist): Gyroscope rotation spike within 650 ms of Stage 1
 * - Stage 3 (Pocket / Face-Down Reflex): Proximity sensor covered within 900 ms of Stage 1
 */
class VaultTheftDetector(
    context: Context,
    private val onSnatchDetected: () -> Unit,
) : SensorEventListener {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var linearAccelSensor: Sensor? = null
    private var rawAccelSensor: Sensor? = null
    private var gyroSensor: Sensor? = null
    private var proximitySensor: Sensor? = null

    private var active = false
    private var triggered = false
    private var sensitivity = VaultTheftSensitivity.BALANCED

    // Thresholds tuned per sensitivity
    private var yankThresholdMs2 = 20.5f
    private var gyroThresholdRadS = 3.8f
    private var proximityNearCm = 3.0f

    // Low-pass gravity filter for devices without virtual TYPE_LINEAR_ACCELERATION
    private val gravity = FloatArray(3)
    private var gravityInit = false

    // Fusion timestamps (uptimeMillis)
    private var lastYankAtMs = 0L
    private var lastGyroSpikeAtMs = 0L
    private var isProximityCovered = false
    private var startedAtMs = 0L

    fun start(mode: VaultTheftSensitivity) {
        stop()
        if (mode == VaultTheftSensitivity.OFF) return
        val sm = sensorManager ?: return

        sensitivity = mode
        when (mode) {
            VaultTheftSensitivity.STRICT -> {
                yankThresholdMs2 = 15.0f
                gyroThresholdRadS = 2.6f
            }
            VaultTheftSensitivity.BALANCED -> {
                yankThresholdMs2 = 20.5f
                gyroThresholdRadS = 3.8f
            }
            VaultTheftSensitivity.OFF -> return
        }

        linearAccelSensor = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        rawAccelSensor = if (linearAccelSensor == null) sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) else null
        gyroSensor = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        proximitySensor = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        proximityNearCm = ((proximitySensor?.maximumRange ?: 5f).coerceAtMost(4.0f) * 0.85f).coerceAtLeast(1.0f)

        val primaryMotion = linearAccelSensor ?: rawAccelSensor ?: return
        // Need at least one secondary confirming sensor (gyro or proximity) to enforce 2-signal fusion
        if (gyroSensor == null && proximitySensor == null) return

        triggered = false
        gravityInit = false
        lastYankAtMs = 0L
        lastGyroSpikeAtMs = 0L
        isProximityCovered = false
        startedAtMs = SystemClock.uptimeMillis()

        active = true
        runCatching {
            sm.registerListener(this, primaryMotion, SensorManager.SENSOR_DELAY_GAME)
            gyroSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            proximitySensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        }.onFailure {
            stop()
        }
    }

    fun stop() {
        if (!active) return
        active = false
        runCatching { sensorManager?.unregisterListener(this) }
        linearAccelSensor = null
        rawAccelSensor = null
        gyroSensor = null
        proximitySensor = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active || triggered) return
        val now = SystemClock.uptimeMillis()
        // Ignore the initial 700 ms warmup window right after unlock/screen transition
        if (now - startedAtMs < 700L) return

        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val mag = magnitude3(event.values[0], event.values[1], event.values[2])
                if (mag >= yankThresholdMs2) {
                    handleYankSpike(now)
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (!gravityInit) {
                    gravity[0] = event.values[0]
                    gravity[1] = event.values[1]
                    gravity[2] = event.values[2]
                    gravityInit = true
                    return
                }
                val alpha = 0.82f
                gravity[0] = alpha * gravity[0] + (1f - alpha) * event.values[0]
                gravity[1] = alpha * gravity[1] + (1f - alpha) * event.values[1]
                gravity[2] = alpha * gravity[2] + (1f - alpha) * event.values[2]
                val lx = event.values[0] - gravity[0]
                val ly = event.values[1] - gravity[1]
                val lz = event.values[2] - gravity[2]
                val mag = magnitude3(lx, ly, lz)
                if (mag >= yankThresholdMs2) {
                    handleYankSpike(now)
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                val omega = magnitude3(event.values[0], event.values[1], event.values[2])
                if (omega >= gyroThresholdRadS) {
                    lastGyroSpikeAtMs = now
                    if (lastYankAtMs > 0L && (now - lastYankAtMs) <= 650L) {
                        fireSnatchLock()
                    }
                }
            }
            Sensor.TYPE_PROXIMITY -> {
                val near = event.values[0] < proximityNearCm
                val newlyCovered = near && !isProximityCovered
                isProximityCovered = near
                if (newlyCovered && lastYankAtMs > 0L && (now - lastYankAtMs) <= 900L) {
                    fireSnatchLock()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun handleYankSpike(now: Long) {
        lastYankAtMs = now
        // Match if a sharp rotation already occurred within the last 350 ms or proximity is covered
        if ((lastGyroSpikeAtMs > 0L && (now - lastGyroSpikeAtMs) <= 350L) || isProximityCovered) {
            fireSnatchLock()
        }
    }

    private fun fireSnatchLock() {
        if (triggered) return
        triggered = true
        stop()
        // Immediately wipe master key in RAM before even hopping to the main thread
        VaultSessionManager.lockAndZeroize()
        mainHandler.post { onSnatchDetected() }
    }

    private fun magnitude3(x: Float, y: Float, z: Float): Float =
        sqrt(x * x + y * y + z * z)
}
