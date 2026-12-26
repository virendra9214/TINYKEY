package com.tinykey.companion

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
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
    val hintText: String = "Connect TinyKey and turn slowly in a circle",
    val sectorMask: Int = 0,
    val sectorCount: Int = 0,
    val lastStepDeltaDb: Float = 0f,
    val isCalibrated: Boolean = false,
    val hasRoomCal: Boolean = false,
    val isWallBlocked: Boolean = false,
    val calibratedRssi20cm: Float = -50f
)

/**
 * Spatial BLE proximity & direction engine:
 *  1) 2-point room calibration (20 cm reference + optional 2 m room path-loss fit)
 *  2) Asymmetric upper-envelope Kalman filter + sudden wall/body shadow gating
 *  3) Hand-held motion detector (TYPE_STEP_DETECTOR + low-threshold linear-accel stride ripple)
 *  4) Background 21x21 (16 m x 16 m) 2D Bayesian likelihood grid fused with 36-bin polar compass
 */
class TinyKeyFinderEngine(context: Context) : SensorEventListener {

    private val prefs = context.getSharedPreferences("tinykey_app", Context.MODE_PRIVATE)
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val stepSensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val linAccelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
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

    // Smooth circular yaw (cos/sin) to eliminate 0/360 jump
    private var yawCos = 1f
    private var yawSin = 0f
    private var yawDeg = 0f
    private var prevMotionYaw = 0f
    private var lastYawJumpMs = 0L

    // 2-point calibration: 20 cm near anchor + optional 2 m room path-loss exponent (n)
    private var isCalibrated = prefs.contains("finder_cal_phone_20cm") || prefs.contains("finder_cal_20cm")
    private var hasRoomCal = prefs.contains("finder_path_exp")
    private var calPhone20cm = prefs.getFloat("finder_cal_phone_20cm", prefs.getFloat("finder_cal_20cm", -50f))
    private var hasKeyCal = prefs.contains("finder_cal_key_20cm")
    private var calKey20cm = prefs.getFloat("finder_cal_key_20cm", -50f)
    private var pathLossExp = prefs.getFloat("finder_path_exp", 2.4f).coerceIn(1.7f, 4.0f)

    private var dynamicKeyOffset = 0f
    private var hasKeyOffset = false

    // Asymmetric upper-envelope Kalman + 8-sample upper-quartile window
    private var rssiX = -70f
    private var rssiP = 12f
    private var hasRssi = false
    private var baselineRssi = calPhone20cm - 14f
    private val recentFused = FloatArray(8)
    private val sortedScratch = FloatArray(8)
    private var recentHead = 0
    private var recentCount = 0
    private var wallBlocked = false
    private var wallBlockedUntilMs = 0L
    private var prevUpperRssi = -70f
    private var prevUpperMs = 0L

    // 36-bin (10 deg) polar orientation histogram + 12 sector coverage ring
    private val dirBins = FloatArray(36)
    private val sectorAges = LongArray(12)
    private var targetWorldDeg = 0f
    private var confidence = 0f

    // Background 2D probability map: 21x21 grid covering [-8.0m .. +8.0m] @ 0.8m/cell
    private val gridSide = 21
    private val gridStepM = 0.8f
    private val gridHalf = 10
    private val probGrid = FloatArray(gridSide * gridSide)
    private var phonePosX = 0f
    private var phonePosY = 0f
    private var totalWalkMeters = 0f

    // Hand-held stride estimator (tolerant to phone held steadily in hand while looking at arrow)
    private var gravityEma = 9.81f
    private var linEma = 0f
    private var lastStepMs = 0L
    private var lastHwStepMs = 0L
    private var preStepRssi: Float? = null
    private var lastStepDelta = 0f
    private var hintOverride = "Turn slowly in a circle to lock direction"

    fun start() {
        resetScan()
        rotSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        stepSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        if (linAccelSensor != null) {
            sensorManager.registerListener(this, linAccelSensor, SensorManager.SENSOR_DELAY_UI)
        } else {
            accelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        }
        if (rotSensor == null) {
            accelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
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

        resetScanState(seedForwardAtDist = 0.20f)
        rssiX = calPhone20cm
        baselineRssi = calPhone20cm - 10f
        preStepRssi = calPhone20cm
        rssiP = 4f
        hasRssi = true
        hintOverride = "Calibrated at 20 cm — ready!"
        publish()
    }

    fun setCalibrated2m(measuredPhone2m: Float, measuredKey2m: Float? = null) {
        val fused2m = if (measuredKey2m != null) {
            val kRef = if (hasKeyCal) calKey20cm else (calPhone20cm + dynamicKeyOffset)
            val lossP = calPhone20cm - measuredPhone2m.coerceIn(-96f, -25f)
            val lossK = kRef - measuredKey2m.coerceIn(-96f, -25f)
            calPhone20cm - (0.5f * lossP + 0.5f * lossK)
        } else {
            measuredPhone2m.coerceIn(-96f, -25f)
        }
        // log10(2.0m / 0.20m) == 1.0 -> n = (R_20cm - R_2m) / 10
        val dropDb = (calPhone20cm - fused2m).coerceIn(17f, 40f)
        pathLossExp = (dropDb / 10.0f).coerceIn(1.7f, 4.0f)
        hasRoomCal = true
        prefs.edit().putFloat("finder_path_exp", pathLossExp).apply()

        resetScanState(seedForwardAtDist = 2.0f)
        rssiX = fused2m
        baselineRssi = fused2m - 4f
        preStepRssi = fused2m
        rssiP = 5f
        hasRssi = true
        hintOverride = "Room calibration saved — follow the arrow"
        publish()
    }

    fun resetScan() {
        resetScanState(seedForwardAtDist = null)
        hasRssi = false
        rssiP = 12f
        preStepRssi = null
        lastStepDelta = 0f
        confidence = 0f
        wallBlocked = false
        wallBlockedUntilMs = 0L
        hintOverride = "Turn slowly in a circle to lock direction"
        publish()
    }

    private fun resetScanState(seedForwardAtDist: Float?) {
        dirBins.fill(0f)
        sectorAges.fill(0L)
        recentHead = 0
        recentCount = 0
        phonePosX = 0f
        phonePosY = 0f
        totalWalkMeters = 0f
        initUniformGrid()

        if (seedForwardAtDist != null) {
            val centerBin = (((yawDeg % 360f) + 360f) % 360f / 10f).roundToInt() % 36
            val kernel = floatArrayOf(0.5f, 1.5f, 3.0f, 1.5f, 0.5f)
            for (kOff in -2..2) {
                dirBins[(centerBin + kOff + 36) % 36] = kernel[kOff + 2]
            }
            val secIdx = (((yawDeg % 360f) + 360f) % 360f / 30f).toInt().coerceIn(0, 11)
            sectorAges[secIdx] = System.currentTimeMillis()
            val rad = yawDeg * (PI.toFloat() / 180f)
            val tx = seedForwardAtDist * cos(rad)
            val ty = seedForwardAtDist * sin(rad)
            updateProbGridTargetPrior(tx, ty, 1.2f)
            recomputeVector()
        }
    }

    private fun initUniformGrid() {
        val v = 1f / probGrid.size
        probGrid.fill(v)
    }

    fun onRssiSamples(rawPhoneRssi: Int?, rawKeyRssi: Int?, dualEnabled: Boolean) {
        if (rawPhoneRssi == null && (!dualEnabled || rawKeyRssi == null)) {
            hasRssi = false
            hintOverride = "Connect TinyKey to start finding"
            publish()
            return
        }

        val pMeas = rawPhoneRssi?.toFloat()?.coerceIn(-100f, -22f)
        val kMeas = if (dualEnabled) rawKeyRssi?.toFloat()?.coerceIn(-100f, -22f) else null

        val fusedMeas: Float
        val baseNoiseR: Float
        if (pMeas != null && kMeas != null) {
            if (!hasKeyCal) {
                val instOffset = kMeas - pMeas
                dynamicKeyOffset = if (!hasKeyOffset) instOffset else (dynamicKeyOffset * 0.85f + instOffset * 0.15f)
                hasKeyOffset = true
            }
            val keyRef = if (hasKeyCal) calKey20cm else (calPhone20cm + dynamicKeyOffset)
            val lossPhone = calPhone20cm - pMeas
            val lossKey = keyRef - kMeas
            fusedMeas = calPhone20cm - (0.5f * lossPhone + 0.5f * lossKey)
            baseNoiseR = 3.5f
        } else if (pMeas != null) {
            fusedMeas = pMeas
            baseNoiseR = 5.8f
        } else {
            val keyRef = if (hasKeyCal) calKey20cm else calPhone20cm
            fusedMeas = calPhone20cm - (keyRef - kMeas!!)
            baseNoiseR = 5.8f
        }

        // Upper-quartile rolling buffer (walls/body attenuate RSSI, upper envelope tracks direct path)
        recentFused[recentHead] = fusedMeas
        recentHead = (recentHead + 1) % recentFused.size
        if (recentCount < recentFused.size) recentCount++
        val upperRssi = computeUpperQuartile()

        val now = System.currentTimeMillis()
        if (!hasRssi) {
            rssiX = fusedMeas
            baselineRssi = fusedMeas
            preStepRssi = fusedMeas
            prevUpperRssi = upperRssi
            prevUpperMs = now
            rssiP = 6f
            hasRssi = true
        } else {
            // Sudden > 6.5 dB dip inside 1.5s without large walk = likely wall or body obstruction
            val suddenDrop = (prevUpperRssi - fusedMeas)
            if (suddenDrop > 6.5f && now - prevUpperMs < 1500L) {
                wallBlocked = true
                wallBlockedUntilMs = now + 2600L
            } else if (now > wallBlockedUntilMs || fusedMeas >= prevUpperRssi - 3.0f) {
                wallBlocked = false
            }
            if (now - prevUpperMs > 1400L || upperRssi > prevUpperRssi) {
                prevUpperRssi = upperRssi
                prevUpperMs = now
            }

            // Asymmetric measurement noise: fast rise to clear signal, slow decay against wall nulls
            val measNoiseR = when {
                fusedMeas >= rssiX - 1.5f -> baseNoiseR
                fusedMeas < rssiX - 5.5f -> baseNoiseR * 3.8f
                else -> baseNoiseR * 1.9f
            }
            val q = 0.55f
            val pPred = rssiP + q
            val k = pPred / (pPred + measNoiseR)
            rssiX += k * (fusedMeas - rssiX)
            rssiP = (1f - k) * pPred
            baselineRssi = baselineRssi * 0.96f + upperRssi * 0.04f
        }

        val effectiveRssi = if (recentCount >= 4) (rssiX * 0.65f + upperRssi * 0.35f) else rssiX
        val distEst = rssiToMeters(effectiveRssi)

        // Decay polar histogram gently (~15s horizon)
        for (i in dirBins.indices) dirBins[i] *= 0.985f

        val delta = effectiveRssi - baselineRssi
        val proximityGain = ((effectiveRssi + 92f) / 38f).coerceIn(0.35f, 1.8f)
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
            val damp = (1f - ((-delta - 0.5f) * 0.04f)).coerceIn(0.84f, 0.98f)
            dirBins[centerBin] *= damp
        }

        // Update background 2D spatial probability map (wall-tolerant wide sigma)
        val spread = maxOf(1.25f, distEst * 0.38f + if (wallBlocked) 1.4f else 0f)
        updateProbGridRangeObservation(distEst, spread, yawDeg, facingClear = !wallBlocked && delta >= -0.5f)

        recomputeVector()
        updateHintText(now, distEst)
        publish(effectiveRssi, distEst)
    }

    private fun computeUpperQuartile(): Float {
        if (recentCount <= 0) return rssiX
        for (i in 0 until recentCount) sortedScratch[i] = recentFused[i]
        sortedScratch.sort(0, recentCount)
        val idx = ((recentCount - 1) * 0.75f).roundToInt().coerceIn(0, recentCount - 1)
        return sortedScratch[idx]
    }

    private fun rssiToMeters(rssiDbm: Float): Float {
        return (0.20 * 10.0.pow(((calPhone20cm - rssiDbm) / (10.0f * pathLossExp)).toDouble()))
            .toFloat()
            .coerceIn(0.15f, 25f)
    }

    private fun updateProbGridRangeObservation(
        distEst: Float,
        sigma: Float,
        facingDeg: Float,
        facingClear: Boolean
    ) {
        val invTwoVar = 1f / (2f * sigma * sigma)
        val yawRad = facingDeg * (PI.toFloat() / 180f)
        val fwdX = cos(yawRad)
        val fwdY = sin(yawRad)
        var sum = 0f

        for (gy in 0 until gridSide) {
            val cy = (gy - gridHalf) * gridStepM
            val dy = cy - phonePosY
            val rowOff = gy * gridSide
            for (gx in 0 until gridSide) {
                val cx = (gx - gridHalf) * gridStepM
                val dx = cx - phonePosX
                val d = hypot(dx, dy)
                val err = d - distEst
                var lik = exp(-(err * err) * invTwoVar)
                if (facingClear && d > 0.35f) {
                    val dot = (dx * fwdX + dy * fwdY) / d
                    if (dot > 0.35f) lik *= (1.0f + 0.16f * dot)
                }
                val idx = rowOff + gx
                // Mix slight uniform prior floor so key moves cleanly if user re-enters from another room
                val updated = (probGrid[idx] * 0.94f + 0.00015f) * (0.25f + 0.75f * lik)
                probGrid[idx] = updated
                sum += updated
            }
        }
        if (sum > 1e-6f) {
            val inv = 1f / sum
            for (i in probGrid.indices) probGrid[i] *= inv
        } else {
            initUniformGrid()
        }
    }

    private fun updateProbGridTargetPrior(tx: Float, ty: Float, sigma: Float) {
        val invTwoVar = 1f / (2f * sigma * sigma)
        var sum = 0f
        for (gy in 0 until gridSide) {
            val cy = (gy - gridHalf) * gridStepM
            val dy = cy - ty
            val rowOff = gy * gridSide
            for (gx in 0 until gridSide) {
                val cx = (gx - gridHalf) * gridStepM
                val dx = cx - tx
                val w = exp(-((dx * dx + dy * dy) * invTwoVar))
                val idx = rowOff + gx
                probGrid[idx] = w
                sum += w
            }
        }
        if (sum > 1e-6f) {
            val inv = 1f / sum
            for (i in probGrid.indices) probGrid[i] *= inv
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val now = System.currentTimeMillis()
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMat, event.values)
                SensorManager.getOrientation(rotMat, orientAngles)
                updateYawRad(orientAngles[0], now)
            }
            Sensor.TYPE_STEP_DETECTOR -> {
                lastHwStepMs = now
                onHandHeldStepDetected(now, strideM = 0.58f)
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                // Only use linear-accel ripple fallback if hardware step detector hasn't just fired
                if (now - lastHwStepMs > 700L) {
                    val mag = sqrt(
                        event.values[0] * event.values[0] +
                            event.values[1] * event.values[1] +
                            event.values[2] * event.values[2]
                    )
                    linEma = linEma * 0.72f + mag * 0.28f
                    // Lower hand-held walking threshold (~0.62 m/s^2) while filtering wrist turns
                    val turningFast = (now - lastYawJumpMs < 350L)
                    if (!turningFast && linEma in 0.62f..4.5f && now - lastStepMs > 440L) {
                        onHandHeldStepDetected(now, strideM = 0.52f)
                    }
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, lastAccel, 0, 3)
                hasAccel = true
                if (rotSensor == null && hasMag) {
                    if (SensorManager.getRotationMatrix(rotMat, null, lastAccel, lastMag)) {
                        SensorManager.getOrientation(rotMat, orientAngles)
                        updateYawRad(orientAngles[0], now)
                    }
                }
                if (linAccelSensor == null && now - lastHwStepMs > 700L) {
                    val mag = sqrt(event.values[0] * event.values[0] + event.values[1] * event.values[1] + event.values[2] * event.values[2])
                    gravityEma = gravityEma * 0.90f + mag * 0.10f
                    val lin = abs(mag - gravityEma)
                    val turningFast = (now - lastYawJumpMs < 350L)
                    if (!turningFast && lin in 0.68f..4.5f && now - lastStepMs > 440L) {
                        onHandHeldStepDetected(now, strideM = 0.52f)
                    }
                }
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, lastMag, 0, 3)
                hasMag = true
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun updateYawRad(rad: Float, now: Long) {
        val c = cos(rad)
        val s = sin(rad)
        yawCos = yawCos * 0.80f + c * 0.20f
        yawSin = yawSin * 0.80f + s * 0.20f
        val deg = (atan2(yawSin, yawCos) * (180.0 / PI)).toFloat()
        val newYaw = ((deg % 360f) + 360f) % 360f
        if (abs(normalize180(newYaw - prevMotionYaw)) > 22f) {
            prevMotionYaw = newYaw
            lastYawJumpMs = now
        }
        yawDeg = newYaw
        publish()
    }

    private fun onHandHeldStepDetected(now: Long, strideM: Float) {
        lastStepMs = now
        val rad = yawDeg * (PI.toFloat() / 180f)
        phonePosX = (phonePosX + strideM * cos(rad)).coerceIn(-6.5f, 6.5f)
        phonePosY = (phonePosY + strideM * sin(rad)).coerceIn(-6.5f, 6.5f)
        totalWalkMeters += strideM

        if (hasRssi) {
            val prev = preStepRssi
            if (prev != null) {
                val stepDelta = rssiX - prev
                lastStepDelta = stepDelta
                if (stepDelta > 0.55f) {
                    val boost = stepDelta * 1.9f
                    val b0 = (((yawDeg % 360f) + 360f) % 360f / 10f).roundToInt() % 36
                    for (kOff in -2..2) {
                        dirBins[(b0 + kOff + 36) % 36] += boost * (1f - abs(kOff) * 0.25f)
                    }
                    dirBins[(b0 + 18) % 36] *= 0.85f
                } else if (stepDelta < -0.55f && !wallBlocked) {
                    val boost = (-stepDelta) * 1.7f
                    val opp = ((((yawDeg + 180f) % 360f) + 360f) % 360f / 10f).roundToInt() % 36
                    val fwd = (((yawDeg % 360f) + 360f) % 360f / 10f).roundToInt() % 36
                    for (kOff in -2..2) {
                        dirBins[(opp + kOff + 36) % 36] += boost * (1f - abs(kOff) * 0.25f)
                    }
                    dirBins[fwd] *= 0.75f
                }
                recomputeVector()
                updateHintText(now, rssiToMeters(rssiX))
                publish()
            }
            preStepRssi = rssiX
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

        // Compute background 2D map centroid relative to current hand position
        var mx = 0f
        var my = 0f
        for (gy in 0 until gridSide) {
            val cy = (gy - gridHalf) * gridStepM
            val rowOff = gy * gridSide
            for (gx in 0 until gridSide) {
                val p = probGrid[rowOff + gx]
                mx += ((gx - gridHalf) * gridStepM) * p
                my += cy * p
            }
        }
        val mapDx = mx - phonePosX
        val mapDy = my - phonePosY
        val mapOffsetMag = hypot(mapDx, mapDy)
        val mapWeight = if (totalWalkMeters >= 1.2f && mapOffsetMag > 0.35f) {
            ((totalWalkMeters - 1.0f) / 3.5f).coerceIn(0f, 0.65f)
        } else 0f

        if (total > 0.01f || mapWeight > 0.05f) {
            val polarMag = hypot(sx, sy).coerceAtLeast(1e-4f)
            val uxPolar = if (total > 0.01f) sx / polarMag else 0f
            val uyPolar = if (total > 0.01f) sy / polarMag else 0f

            val uxMap = if (mapOffsetMag > 1e-4f) mapDx / mapOffsetMag else 0f
            val uyMap = if (mapOffsetMag > 1e-4f) mapDy / mapOffsetMag else 0f

            val bx = uxPolar * (1f - mapWeight) + uxMap * mapWeight
            val by = uyPolar * (1f - mapWeight) + uyMap * mapWeight
            val rawDeg = (atan2(by, bx) * (180.0 / PI)).toFloat()
            targetWorldDeg = ((rawDeg % 360f) + 360f) % 360f

            val polarConf = if (total > 0.01f) (polarMag / total) else 0f
            val activeSectors = sectorMaskAndCount().second
            val coverageFactor = maxOf((activeSectors / 6f).coerceIn(0.25f, 1f), mapWeight * 0.9f)
            confidence = ((polarConf * (1f - mapWeight * 0.4f) + mapWeight * 0.85f) * coverageFactor).coerceIn(0f, 1f)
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

    private fun updateHintText(now: Long, estDist: Float) {
        val (_, cnt) = sectorMaskAndCount()
        hintOverride = when {
            estDist <= 0.65f -> "Right here! Tap Ring TinyKey to spot it"
            wallBlocked -> "Signal blocked nearby — step into open space"
            cnt < 4 && totalWalkMeters < 1.2f -> "Turn slowly in a circle to lock direction"
            now - lastStepMs < 2600L && lastStepDelta > 0.6f -> "Getting warmer — keep walking forward"
            now - lastStepMs < 2600L && lastStepDelta < -0.6f -> "Getting colder — turn toward the arrow"
            confidence >= 0.45f -> "Walk steadily toward the arrow"
            else -> "Take a few steps or turn slowly to refine"
        }
    }

    private fun publish(effectiveRssi: Float = rssiX, distMeters: Float? = if (hasRssi) rssiToMeters(rssiX) else null) {
        val rel = normalize180(targetWorldDeg - yawDeg)
        val zone = when {
            distMeters == null -> "DISCONNECTED"
            distMeters <= 0.65f -> "HERE"
            distMeters <= 1.80f -> "CLOSE"
            distMeters <= 5.00f -> "NEAR"
            else -> "FAR"
        }
        val (mask, cnt) = sectorMaskAndCount()
        _state.value = FinderUiState(
            phoneYawDeg = yawDeg,
            arrowRelDeg = rel,
            targetWorldDeg = targetWorldDeg,
            confidence = confidence,
            filteredRssi = if (hasRssi) effectiveRssi else null,
            estimatedMeters = distMeters,
            zoneLabel = zone,
            hintText = hintOverride,
            sectorMask = mask,
            sectorCount = cnt,
            lastStepDeltaDb = lastStepDelta,
            isCalibrated = isCalibrated,
            hasRoomCal = hasRoomCal,
            isWallBlocked = wallBlocked,
            calibratedRssi20cm = calPhone20cm
        )
    }

    private fun normalize180(deg: Float): Float {
        var d = ((deg + 180f) % 360f + 360f) % 360f - 180f
        if (d < -180f) d += 360f
        return d
    }
}
