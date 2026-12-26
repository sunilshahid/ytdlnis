package com.deniscerri.ytdl.vault

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Lightweight on-device Snatch / Theft Detection Lock for Private Vault.
 *
 * Activates ONLY while the Vault is unlocked and unregisters all sensor listeners the instant
 * the Vault locks. Never touches the camera or network.
 *
 * Requires a 2-signal match designed to ignore normal portrait <-> landscape rotations and
 * single-sample hand bumps:
 * - Stage 1 (Sustained Yank): Multi-sample linear acceleration burst with real velocity change
 *   (`Delta-v`), rejecting single 20 ms wrist stop-jerks.
 * - Stage 2 (3D Out-of-Plane Tumble): X/Y tilt gyroscope spike within 650 ms of Stage 1,
 *   ignoring pure flat in-plane Z-axis portrait <-> landscape turns.
 * - Stage 3 (Fresh Pocket / Face-Down Reflex): A *new* proximity sensor cover transition within
 *   900 ms *after* Stage 1 (never firing solely because a finger was already resting over the
 *   top bezel while holding the phone in landscape).
 */
class VaultTheftDetector internal constructor(
    private val sensorManager: SensorManager?,
    private val mainHandler: Handler?,
    private val onSnatchDetected: () -> Unit,
    private val lockSessionOnSnatch: Boolean = true,
) : SensorEventListener {

    constructor(
        context: Context,
        onSnatchDetected: () -> Unit,
    ) : this(
        sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager,
        mainHandler = Handler(Looper.getMainLooper()),
        onSnatchDetected = onSnatchDetected,
        lockSessionOnSnatch = true,
    )

    private var linearAccelSensor: Sensor? = null
    private var rawAccelSensor: Sensor? = null
    private var gravitySensor: Sensor? = null
    private var gyroSensor: Sensor? = null
    private var proximitySensor: Sensor? = null

    private var active = false
    private var triggered = false
    private var sensitivity = VaultTheftSensitivity.BALANCED

    // Thresholds tuned per sensitivity
    private var yankSampleThresholdMs2 = 18.0f
    private var yankMinSamples = 3
    private var yankMinDeltaV = 1.45f
    private var yankExtremePeakMs2 = 28.0f
    private var yankExtremeDeltaV = 1.00f
    private var tiltGyroThresholdRadS = 3.6f
    private var proximityNearCm = 3.0f

    // Gravity reference (prefers TYPE_GRAVITY sensor before low-pass accelerometer filter, VA-M15)
    private val gravity = FloatArray(3)
    private var gravityInit = false
    private var hasHardwareGravitySample = false

    // Sustained-yank signed 3-axis velocity vector accumulator (VA-M15: oscillatory shakes cancel out)
    private var lastAccelAtMs = 0L
    private var yankBurstStartMs = 0L
    private var yankBurstLastSampleMs = 0L
    private var yankBurstSamples = 0
    private var yankBurstDvX = 0f
    private var yankBurstDvY = 0f
    private var yankBurstDvZ = 0f
    private var yankBurstPeak = 0f

    // Fusion timestamps (uptimeMillis)
    private var lastYankAtMs = 0L
    private var lastTiltGyroSpikeAtMs = 0L
    private var proximityInitialized = false
    private var isProximityCovered = false
    private var startedAtMs = 0L
    @Volatile
    private var suppressUntilMs = 0L

    fun start(mode: VaultTheftSensitivity) {
        stop()
        if (mode == VaultTheftSensitivity.OFF) return
        val sm = sensorManager ?: return

        configureThresholds(mode)

        linearAccelSensor = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        rawAccelSensor = if (linearAccelSensor == null) sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) else null
        gravitySensor = if (rawAccelSensor != null) sm.getDefaultSensor(Sensor.TYPE_GRAVITY) else null
        gyroSensor = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        proximitySensor = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        proximityNearCm = ((proximitySensor?.maximumRange ?: 5f).coerceAtMost(4.0f) * 0.85f).coerceAtLeast(1.0f)

        val primaryMotion = linearAccelSensor ?: rawAccelSensor ?: return
        // Need at least one secondary confirming sensor (gyro or proximity) to enforce 2-signal fusion
        if (gyroSensor == null && proximitySensor == null) return

        resetRuntimeState(SystemClock.uptimeMillis())
        active = true
        val ok = runCatching {
            val primaryOk = sm.registerListener(this, primaryMotion, SensorManager.SENSOR_DELAY_GAME)
            if (!primaryOk) return@runCatching false
            gravitySensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            val gyroOk = gyroSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) } == true
            val proxOk = proximitySensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } == true
            gyroOk || proxOk
        }.getOrDefault(false)
        if (!ok) {
            stop()
        }
    }

    /**
     * Suppresses false snatch triggers across an intentional portrait <-> landscape rotation.
     */
    fun notifyOrientationChanged(nowMs: Long = SystemClock.uptimeMillis()) {
        suppressUntilMs = maxOf(suppressUntilMs, nowMs + ORIENTATION_GRACE_MS)
        resetYankBurst()
        lastYankAtMs = 0L
        lastTiltGyroSpikeAtMs = 0L
    }

    fun stop() {
        if (!active) return
        active = false
        runCatching { sensorManager?.unregisterListener(this) }
        linearAccelSensor = null
        rawAccelSensor = null
        gravitySensor = null
        gyroSensor = null
        proximitySensor = null
    }

    internal fun startForTest(mode: VaultTheftSensitivity, nowMs: Long = 10_000L) {
        configureThresholds(mode)
        proximityNearCm = 3.0f
        resetRuntimeState(nowMs)
        active = mode != VaultTheftSensitivity.OFF
    }

    private fun configureThresholds(mode: VaultTheftSensitivity) {
        sensitivity = mode
        when (mode) {
            VaultTheftSensitivity.STRICT -> {
                yankSampleThresholdMs2 = 14.0f
                yankMinSamples = 3
                yankMinDeltaV = 1.05f
                yankExtremePeakMs2 = 24.0f
                yankExtremeDeltaV = 0.80f
                tiltGyroThresholdRadS = 2.5f
            }
            VaultTheftSensitivity.BALANCED -> {
                yankSampleThresholdMs2 = 18.0f
                yankMinSamples = 3
                yankMinDeltaV = 1.45f
                yankExtremePeakMs2 = 28.0f
                yankExtremeDeltaV = 1.00f
                tiltGyroThresholdRadS = 3.6f
            }
            VaultTheftSensitivity.OFF -> Unit
        }
    }

    private fun resetRuntimeState(nowMs: Long) {
        triggered = false
        gravityInit = false
        hasHardwareGravitySample = false
        lastAccelAtMs = 0L
        resetYankBurst()
        lastYankAtMs = 0L
        lastTiltGyroSpikeAtMs = 0L
        proximityInitialized = false
        isProximityCovered = false
        startedAtMs = nowMs
        suppressUntilMs = nowMs + STARTUP_WARMUP_MS
    }

    private fun resetYankBurst() {
        yankBurstStartMs = 0L
        yankBurstLastSampleMs = 0L
        yankBurstSamples = 0
        yankBurstDvX = 0f
        yankBurstDvY = 0f
        yankBurstDvZ = 0f
        yankBurstPeak = 0f
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active || triggered) return
        val now = SystemClock.uptimeMillis()

        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                onLinearAccelSample(event.values[0], event.values[1], event.values[2], now)
            }
            Sensor.TYPE_GRAVITY -> {
                gravity[0] = event.values[0]
                gravity[1] = event.values[1]
                gravity[2] = event.values[2]
                gravityInit = true
                hasHardwareGravitySample = true
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (!gravityInit) {
                    gravity[0] = event.values[0]
                    gravity[1] = event.values[1]
                    gravity[2] = event.values[2]
                    gravityInit = true
                    return
                }
                if (!hasHardwareGravitySample) {
                    val alpha = 0.82f
                    gravity[0] = alpha * gravity[0] + (1f - alpha) * event.values[0]
                    gravity[1] = alpha * gravity[1] + (1f - alpha) * event.values[1]
                    gravity[2] = alpha * gravity[2] + (1f - alpha) * event.values[2]
                }
                val lx = event.values[0] - gravity[0]
                val ly = event.values[1] - gravity[1]
                val lz = event.values[2] - gravity[2]
                onLinearAccelSample(lx, ly, lz, now)
            }
            Sensor.TYPE_GYROSCOPE -> {
                onGyroSample(event.values[0], event.values[1], event.values[2], now)
            }
            Sensor.TYPE_PROXIMITY -> {
                onProximitySample(event.values[0], now)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    internal fun onLinearAccelSample(mag: Float, now: Long) = onLinearAccelSample(mag, 0f, 0f, now)

    internal fun onLinearAccelSample(ax: Float, ay: Float, az: Float, now: Long) {
        if (!active || triggered) return
        val dtSec = if (lastAccelAtMs > 0L) {
            ((now - lastAccelAtMs) / 1000f).coerceIn(0.005f, 0.060f)
        } else {
            0.020f
        }
        lastAccelAtMs = now

        if (now < suppressUntilMs) {
            resetYankBurst()
            return
        }

        val mag = magnitude3(ax, ay, az)
        if (mag >= yankSampleThresholdMs2) {
            if (yankBurstStartMs == 0L ||
                (now - yankBurstLastSampleMs) > YANK_SAMPLE_GAP_MS ||
                (now - yankBurstStartMs) > YANK_BURST_WINDOW_MS
            ) {
                yankBurstStartMs = now
                yankBurstSamples = 1
                yankBurstDvX = ax * dtSec
                yankBurstDvY = ay * dtSec
                yankBurstDvZ = az * dtSec
                yankBurstPeak = mag
            } else {
                yankBurstSamples++
                yankBurstDvX += ax * dtSec
                yankBurstDvY += ay * dtSec
                yankBurstDvZ += az * dtSec
                if (mag > yankBurstPeak) yankBurstPeak = mag
            }
            yankBurstLastSampleMs = now

            val netDeltaV = magnitude3(yankBurstDvX, yankBurstDvY, yankBurstDvZ)
            val sustainedYank =
                (yankBurstSamples >= yankMinSamples && netDeltaV >= yankMinDeltaV) ||
                    (yankBurstSamples >= 2 && yankBurstPeak >= yankExtremePeakMs2 && netDeltaV >= yankExtremeDeltaV)
            if (sustainedYank) {
                handleSustainedYank(now)
            }
        } else if (yankBurstLastSampleMs > 0L && (now - yankBurstLastSampleMs) > YANK_SAMPLE_GAP_MS) {
            resetYankBurst()
        }
    }

    internal fun onGyroSample(gx: Float, gy: Float, gz: Float, now: Long) {
        if (!active || triggered || now < suppressUntilMs) return
        // Pure Z-axis rotation is turning the phone flat in-plane (portrait <-> landscape).
        // Require genuine out-of-plane X/Y tilt velocity for a snatch wrench/tumble.
        val tiltOmega = sqrt(gx * gx + gy * gy)
        val absGz = abs(gz)
        if (absGz > tiltOmega * IN_PLANE_Z_DOMINANCE_RATIO && tiltOmega < tiltGyroThresholdRadS * 1.25f) {
            return
        }
        if (tiltOmega >= tiltGyroThresholdRadS) {
            lastTiltGyroSpikeAtMs = now
            if (lastYankAtMs > 0L && (now - lastYankAtMs) <= GYRO_AFTER_YANK_WINDOW_MS) {
                fireSnatchLock()
            }
        }
    }

    internal fun onProximitySample(distanceCm: Float, now: Long) {
        if (!active || triggered) return
        val near = distanceCm < proximityNearCm
        if (!proximityInitialized) {
            proximityInitialized = true
            isProximityCovered = near
            return
        }
        val newlyCovered = near && !isProximityCovered
        isProximityCovered = near
        if (now < suppressUntilMs) return
        if (newlyCovered &&
            lastYankAtMs > 0L &&
            now >= lastYankAtMs &&
            (now - lastYankAtMs) <= PROXIMITY_AFTER_YANK_WINDOW_MS
        ) {
            fireSnatchLock()
        }
    }

    private fun handleSustainedYank(now: Long) {
        lastYankAtMs = now
        // Match ONLY if a genuine out-of-plane 3D tilt occurred just before this sustained yank.
        // Steady-state proximity cover (e.g. holding the top bezel in landscape) never triggers here.
        if (lastTiltGyroSpikeAtMs > 0L && (now - lastTiltGyroSpikeAtMs) <= YANK_AFTER_GYRO_WINDOW_MS) {
            fireSnatchLock()
        }
    }

    private fun fireSnatchLock() {
        if (triggered) return
        triggered = true
        stop()
        if (lockSessionOnSnatch) {
            // Immediately wipe master key in RAM before even hopping to the main thread
            VaultSessionManager.lockAndZeroize()
        }
        if (mainHandler != null) {
            mainHandler.post { onSnatchDetected() }
        } else {
            onSnatchDetected()
        }
    }

    private fun magnitude3(x: Float, y: Float, z: Float): Float =
        sqrt(x * x + y * y + z * z)

    private companion object {
        const val STARTUP_WARMUP_MS = 700L
        const val ORIENTATION_GRACE_MS = 900L
        const val YANK_SAMPLE_GAP_MS = 120L
        const val YANK_BURST_WINDOW_MS = 220L
        const val GYRO_AFTER_YANK_WINDOW_MS = 650L
        const val YANK_AFTER_GYRO_WINDOW_MS = 350L
        const val PROXIMITY_AFTER_YANK_WINDOW_MS = 900L
        const val IN_PLANE_Z_DOMINANCE_RATIO = 1.4f
    }
}
