package com.tinykey.companion

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class FinderUiState(
    val phoneYawDeg: Float = 0f,
    val arrowRelDeg: Float = 0f,
    val targetWorldDeg: Float = 0f,
    val confidence: Float = 0f,
    val filteredRssi: Float? = null,
    val estimatedMeters: Float? = null,
    val zoneLabel: String = "WAITING",
    val hintText: String = "Connect TinyKey and turn slowly 360°",
    val sectorMask: Int = 0,
    val sectorCount: Int = 0,
    val lastStepDeltaDb: Float = 0f,
    val isCalibrated: Boolean = false,
    val calibratedRssi20cm: Float = -50f
)

/**
 * Multi-factor BLE directional heuristic engine combining:
 *  1) 1D Kalman-filtered BLE RSSI + 20 cm reference-calibrated proximity estimation
 *  2) Tilt-compensated rotation-vector phone compass heading
 *  3) 36-bin (10°) body-shadow polar signal histogram
 *  4) Accelerometer step-detection + walk-gradient ("hotter / colder") bearing correction
 */
class TinyKeyFinderEngine(context: Context) : SensorEventListener {

    private val prefs = context.getSharedPreferences("tinykey_app", Context.MODE_PRIVATE)
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val _state = MutableStateFlow(FinderUiState())
    val state: StateFlow<FinderUiState> = _state

    private val rotMat = FloatArray(9)
    private val orientAngles = FloatArray(3)
    private val lastAccel = FloatArray(3)
    private val lastMag = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false

    // Circular yaw smoothing using unit vector (cos, sin) to eliminate 0/360 jump
    private var yawCos = 1f
    private var yawSin = 0f
    private var yawDeg = 0f

    // 1D Kalman state for fused BLE RSSI (dBm) + 20 cm dual-side calibration reference
    private var isCalibrated = prefs.contains("finder_cal_phone_20cm") || prefs.contains("finder_cal_20cm")
    private var calPhone20cm = prefs.getFloat("finder_cal_phone_20cm", prefs.getFloat("finder_cal_20cm", -50f))
    private var hasKeyCal = prefs.contains("finder_cal_key_20cm")
    private var calKey20cm = prefs.getFloat("finder_cal_key_20cm", -50f)
    private var dynamicKeyOffset = 0f
    private var hasKeyOffset = false
    private var rssiX = -70f
    private var rssiP = 12f
    private var hasRssi = false
    private var baselineRssi = calPhone20cm - 14f

    // 36-bin (10° per bin) confidence distribution around 360° world azimuth
    private val dirBins = FloatArray(36)
    private val sectorAges = LongArray(12)
    private var targetWorldDeg = 0f
    private var confidence = 0f

    // Accelerometer peak step detector (zero extra permissions)
    private var gravityEma = 9.81f
    private var lastStepMs = 0L
    private var preStepRssi: Float? = null
    private var lastStepDelta = 0f
    private var hintOverride = "Turn slowly 360° to lock direction"

    fun start() {
        resetScan()
        rotSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        accelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        if (rotSensor == null) {
            magSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    fun setCalibrated20cm(measuredPhone20cm: Float, measuredKey20cm: Float? = null) {
        calPhone20cm = measuredPhone20cm.coerceIn(-80f, -22f)
        isCalibrated = true
        val ed = prefs.edit().putFloat("finder_cal_phone_20cm", calPhone20cm)
        if (measuredKey20cm != null) {
            calKey20cm = measuredKey20cm.coerceIn(-80f, -22f)
            hasKeyCal = true
            dynamicKeyOffset = calKey20cm - calPhone20cm
            hasKeyOffset = true
            ed.putFloat("finder_cal_key_20cm", calKey20cm)
        } else {
            hasKeyCal = false
            hasKeyOffset = false
            ed.remove("finder_cal_key_20cm")
        }
        ed.apply()

        dirBins.fill(0f)
        sectorAges.fill(0L)
        rssiX = calPhone20cm
        baselineRssi = calPhone20cm - 10f
        preStepRssi = calPhone20cm
        rssiP = 4f
        hasRssi = true

        // Seed forward bearing along current phone upper-edge heading where key was placed (20 cm away)
        val centerBin = (((yawDeg % 360f) + 360f) % 360f / 10f).roundToInt() % 36
        val kernel = floatArrayOf(0.5f, 1.5f, 3.0f, 1.5f, 0.5f)
        for (kOff in -2..2) {
            dirBins[(centerBin + kOff + 36) % 36] = kernel[kOff + 2]
        }
        val secIdx = (((yawDeg % 360f) + 360f) % 360f / 30f).toInt().coerceIn(0, 11)
        sectorAges[secIdx] = System.currentTimeMillis()
        recomputeVector()
        hintOverride = "Calibrated — ready to search!"
        publish()
    }

    fun resetScan() {
        dirBins.fill(0f)
        sectorAges.fill(0L)
        hasRssi = false
        rssiP = 12f
        preStepRssi = null
        lastStepDelta = 0f
        confidence = 0f
        hintOverride = "Turn slowly in a circle to find direction"
        publish()
    }

    fun onRssiSamples(rawPhoneRssi: Int?, rawKeyRssi: Int?, dualEnabled: Boolean) {
        if (rawPhoneRssi == null && (!dualEnabled || rawKeyRssi == null)) {
            hasRssi = false
            hintOverride = "Connect to TinyKey to begin finding"
            publish()
            return
        }

        val pMeas = rawPhoneRssi?.toFloat()?.coerceIn(-100f, -22f)
        val kMeas = if (dualEnabled) rawKeyRssi?.toFloat()?.coerceIn(-100f, -22f) else null

        val fusedMeas: Float
        val measNoiseR: Float
        if (pMeas != null && kMeas != null) {
            if (!hasKeyCal) {
                // Smoothly align uncalibrated TinyKey RX offset with Phone RX so fusion stays bias-free
                val instOffset = kMeas - pMeas
                dynamicKeyOffset = if (!hasKeyOffset) instOffset else (dynamicKeyOffset * 0.85f + instOffset * 0.15f)
                hasKeyOffset = true
            }
            val keyRef = if (hasKeyCal) calKey20cm else (calPhone20cm + dynamicKeyOffset)
            val lossPhone = calPhone20cm - pMeas
            val lossKey = keyRef - kMeas
            val avgLoss = 0.5f * lossPhone + 0.5f * lossKey
            fusedMeas = calPhone20cm - avgLoss
            measNoiseR = 3.8f // Dual-antenna return signal fusion reduces multipath variance
        } else if (pMeas != null) {
            fusedMeas = pMeas
            measNoiseR = 6.5f
        } else {
            val keyRef = if (hasKeyCal) calKey20cm else calPhone20cm
            fusedMeas = calPhone20cm - (keyRef - kMeas!!)
            measNoiseR = 6.5f
        }

        if (!hasRssi) {
            rssiX = fusedMeas
            baselineRssi = fusedMeas
            preStepRssi = fusedMeas
            rssiP = 6f
            hasRssi = true
        } else {
            val q = 0.65f
            val pPred = rssiP + q
            val k = pPred / (pPred + measNoiseR)
            rssiX += k * (fusedMeas - rssiX)
            rssiP = (1f - k) * pPred
            baselineRssi = baselineRssi * 0.96f + rssiX * 0.04f
        }

        val now = System.currentTimeMillis()
        // Decay bins slightly so stale reflections fade over ~14s
        for (i in dirBins.indices) {
            dirBins[i] *= 0.985f
        }

        // Factor 1: Polar Orientation / Body-Shadow Peak Weighting
        val delta = rssiX - baselineRssi
        val proximityGain = ((rssiX + 92f) / 38f).coerceIn(0.35f, 1.8f)
        val centerBin = (((yawDeg % 360f) + 360f) % 360f / 10f).roundToInt() % 36
        val sectorIdx = (((yawDeg % 360f) + 360f) % 360f / 30f).toInt().coerceIn(0, 11)
        sectorAges[sectorIdx] = now

        val kernel = floatArrayOf(0.35f, 0.75f, 1.0f, 0.75f, 0.35f)
        if (delta >= -0.5f) {
            val weight = (0.45f + maxOf(0f, delta) * 0.85f) * proximityGain
            for (kOff in -2..2) {
                val b = (centerBin + kOff + 36) % 36
                dirBins[b] += weight * kernel[kOff + 2]
            }
        } else {
            // Signal noticeably weaker here -> softly attenuate facing bin
            val damp = (1f - ((-delta - 0.5f) * 0.04f)).coerceIn(0.84f, 0.98f)
            dirBins[centerBin] *= damp
        }

        recomputeVector()
        updateHintText(now)
        publish()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMat, event.values)
                SensorManager.getOrientation(rotMat, orientAngles)
                updateYawRad(orientAngles[0])
            }
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, lastAccel, 0, 3)
                hasAccel = true
                if (rotSensor == null && hasMag) {
                    if (SensorManager.getRotationMatrix(rotMat, null, lastAccel, lastMag)) {
                        SensorManager.getOrientation(rotMat, orientAngles)
                        updateYawRad(orientAngles[0])
                    }
                }
                detectWalkStep(event.values[0], event.values[1], event.values[2])
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, lastMag, 0, 3)
                hasMag = true
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun updateYawRad(rad: Float) {
        val c = cos(rad)
        val s = sin(rad)
        yawCos = yawCos * 0.82f + c * 0.18f
        yawSin = yawSin * 0.82f + s * 0.18f
        val deg = (atan2(yawSin, yawCos) * (180.0 / PI)).toFloat()
        yawDeg = ((deg % 360f) + 360f) % 360f
        publish()
    }

    private fun detectWalkStep(ax: Float, ay: Float, az: Float) {
        val mag = sqrt(ax * ax + ay * ay + az * az)
        gravityEma = gravityEma * 0.92f + mag * 0.08f
        val lin = mag - gravityEma
        val now = System.currentTimeMillis()
        // Peak acceleration characteristic of a footstep (> 1.45 m/s^2 above gravity)
        if (lin > 1.45f && now - lastStepMs > 380L) {
            lastStepMs = now
            if (hasRssi) {
                val prev = preStepRssi
                if (prev != null) {
                    val stepDelta = rssiX - prev
                    lastStepDelta = stepDelta
                    if (stepDelta > 0.55f) {
                        // Walking forward improved signal -> boost bins along current heading
                        val boost = stepDelta * 2.1f
                        val b0 = (((yawDeg % 360f) + 360f) % 360f / 10f).roundToInt() % 36
                        for (kOff in -2..2) {
                            dirBins[(b0 + kOff + 36) % 36] += boost * (1f - kotlin.math.abs(kOff) * 0.25f)
                        }
                        dirBins[(b0 + 18) % 36] *= 0.82f
                    } else if (stepDelta < -0.55f) {
                        // Walking forward weakened signal -> TinyKey is likely behind us!
                        val boost = (-stepDelta) * 1.9f
                        val opp = ((((yawDeg + 180f) % 360f) + 360f) % 360f / 10f).roundToInt() % 36
                        val fwd = (((yawDeg % 360f) + 360f) % 360f / 10f).roundToInt() % 36
                        for (kOff in -2..2) {
                            dirBins[(opp + kOff + 36) % 36] += boost * (1f - kotlin.math.abs(kOff) * 0.25f)
                        }
                        dirBins[fwd] *= 0.72f
                    }
                    recomputeVector()
                    updateHintText(now)
                    publish()
                }
                preStepRssi = rssiX
            }
        }
    }

    private fun recomputeVector() {
        var sx = 0f
        var sy = 0f
        var total = 0f
        for (i in dirBins.indices) {
            val w = dirBins[i]
            if (w <= 0f) continue
            val rad = (i * 10.0 * PI / 180.0).toFloat()
            sx += w * cos(rad)
            sy += w * sin(rad)
            total += w
        }
        if (total > 0.01f) {
            val mag = hypot(sx, sy)
            val rawDeg = (atan2(sy, sx) * (180.0 / PI)).toFloat()
            targetWorldDeg = ((rawDeg % 360f) + 360f) % 360f
            val activeSectors = sectorMaskAndCount().second
            val coverageFactor = (activeSectors / 6f).coerceIn(0.25f, 1f)
            confidence = ((mag / total) * coverageFactor).coerceIn(0f, 1f)
        } else {
            confidence = 0f
        }
    }

    private fun sectorMaskAndCount(): Pair<Int, Int> {
        val now = System.currentTimeMillis()
        var mask = 0
        var cnt = 0
        for (i in 0 until 12) {
            if (sectorAges[i] > 0L && now - sectorAges[i] < 22_000L) {
                mask = mask or (1 shl i)
                cnt++
            }
        }
        return mask to cnt
    }

    private fun updateHintText(now: Long) {
        val (_, cnt) = sectorMaskAndCount()
        val estDist = (0.20 * 10.0.pow(((calPhone20cm - rssiX) / (10.0f * 2.4f)).toDouble())).toFloat()
        hintOverride = when {
            estDist <= 0.70f -> "You're right here! Tap Ring TinyKey to spot it"
            cnt < 4 -> "Turn slowly in a circle to locate direction"
            now - lastStepMs < 2500L && lastStepDelta > 0.6f -> "Getting warmer — keep walking forward"
            now - lastStepMs < 2500L && lastStepDelta < -0.6f -> "Getting colder — follow the arrow"
            confidence >= 0.45f -> "Follow the arrow and walk slowly"
            else -> "Take a few steps or turn slowly to refine direction"
        }
    }

    private fun publish() {
        val rel = normalize180(targetWorldDeg - yawDeg)
        // Calibrated log-distance path loss around 20 cm (0.20 m) reference
        val distMeters = if (hasRssi) {
            (0.20 * 10.0.pow(((calPhone20cm - rssiX) / (10.0f * 2.4f)).toDouble()))
                .toFloat()
                .coerceIn(0.15f, 25f)
        } else null
        val zone = when {
            distMeters == null -> "DISCONNECTED"
            distMeters <= 0.70f -> "HERE"
            distMeters <= 2.00f -> "CLOSE"
            distMeters <= 5.50f -> "NEAR"
            else -> "FAR"
        }
        val (mask, cnt) = sectorMaskAndCount()
        _state.value = FinderUiState(
            phoneYawDeg = yawDeg,
            arrowRelDeg = rel,
            targetWorldDeg = targetWorldDeg,
            confidence = confidence,
            filteredRssi = if (hasRssi) rssiX else null,
            estimatedMeters = distMeters,
            zoneLabel = zone,
            hintText = hintOverride,
            sectorMask = mask,
            sectorCount = cnt,
            lastStepDeltaDb = lastStepDelta,
            isCalibrated = isCalibrated,
            calibratedRssi20cm = calPhone20cm
        )
    }

    private fun normalize180(deg: Float): Float {
        var d = ((deg + 180f) % 360f + 360f) % 360f - 180f
        if (d < -180f) d += 360f
        return d
    }
}
