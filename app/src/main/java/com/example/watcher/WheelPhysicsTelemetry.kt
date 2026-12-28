package com.example.watcher

import android.graphics.Bitmap
import com.example.engine.PredictionSnapshot
import com.example.engine.WheelGeometry
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class SpinCyclePhase(val label: String) {
  IDLE("Idle"),
  FAST_ORBIT("Fast Orbit · Pre-Drop"),
  PRE_DROP_DECEL("Dropping · Pre-Spin"),
  SETTLED("Settled"),
}

data class PhysicsTelemetrySnapshot(
  val ballMotionEnergy: Double = 0.0,
  val rotorMotionEnergy: Double = 0.0,
  val estimatedBallRpm: Double = 0.0,
  val estimatedRotorRpm: Double = 0.0,
  val ballLapMs: Double = 0.0,
  val ballDecelRpmPerSec: Double = 0.0,
  val estimatedDropSec: Double = 0.0,
  val estimatedBallSpeedLabel: String = "Idle",
  val spinCyclePhase: SpinCyclePhase = SpinCyclePhase.IDLE,
  val spinBounceCount: Int = 0,
  val bounceImpulseIndex: Double = 0.0,
  val tableTiltDeg: Double = 0.0,
  val tableTiltAzimuthDeg: Double = 0.0,
  val tableTiltSummary: String = "Flat (0.0° · Needs spin data)",
  val isSpinInMotion: Boolean = false,
  val decelPhaseDetected: Boolean = false,
  val liveKinematicTargetId: Int? = null,
)

data class TableTiltEstimate(
  val tiltDeg: Double,
  val azimuthDeg: Double,
  val summary: String,
)

/**
 * Infers roulette TABLE tilt strictly from wheel-plane drop-zone distribution & rim asymmetry
 * (never from handheld phone accelerometer sensors).
 */
object TableTiltEstimator {

  fun inferFromWheelDistribution(
    snapshot: PredictionSnapshot?,
    rimTiltDeg: Double = 0.0,
    rimAzimuthDeg: Double = 0.0,
  ): TableTiltEstimate {
    if (snapshot == null || snapshot.totalSpins < 6) {
      return if (rimTiltDeg >= 0.4) {
        TableTiltEstimate(
          tiltDeg = rimTiltDeg,
          azimuthDeg = rimAzimuthDeg,
          summary = String.format("~%.1f° rim slope @ %.0f°", rimTiltDeg, rimAzimuthDeg),
        )
      } else {
        TableTiltEstimate(
          tiltDeg = 0.0,
          azimuthDeg = 0.0,
          summary = "Table Flat / Calibrating spins",
        )
      }
    }

    val preds = snapshot.pocketPredictionsByIndex
    val n = preds.size.coerceAtLeast(1)
    var vecX = 0.0
    var vecY = 0.0
    for (p in preds) {
      val angle = (2.0 * Math.PI * p.pocket.wheelIndex.toDouble()) / n.toDouble()
      vecX += p.ensembleProb * cos(angle)
      vecY += p.ensembleProb * sin(angle)
    }

    val radialMagnitude = sqrt(vecX * vecX + vecY * vecY)
    val wheelAzimuth = (Math.toDegrees(atan2(vecY, vecX)) + 360.0) % 360.0
    // Map statistical drop-zone concentration + KL divergence into estimated physical table tilt (0.0°..3.5°)
    val statTilt = ((radialMagnitude * 14.0) + (snapshot.klDivergence * 6.0)).coerceIn(0.0, 3.5)
    val combinedTilt =
      if (rimTiltDeg >= 0.4 && snapshot.totalSpins < 15) {
        (statTilt * 0.65 + rimTiltDeg * 0.35).coerceIn(0.0, 3.5)
      } else {
        statTilt
      }

    val arcLabels =
      snapshot.recommendedNeighbors
        .take(3)
        .joinToString("-") { it.displayLabel }

    val summary =
      when {
        combinedTilt < 0.35 -> String.format("Balanced (~%.1f°)", combinedTilt)
        else -> String.format("~%.1f° toward #%s", combinedTilt, arcLabels)
      }

    return TableTiltEstimate(
      tiltDeg = combinedTilt,
      azimuthDeg = wheelAzimuth,
      summary = summary,
    )
  }
}

/**
 * Compares consecutive screen frames on a compact 48x48 luminance grid to quantify:
 * - Outer-track ball angular velocity (RPM), lap time (ms), and deceleration slope (RPM/s)
 * - Inner-rotor angular velocity (RPM)
 * - Discrete deflector/fret bounces (`spinBounceCount` + `bounceImpulseIndex`)
 * - Rim motion asymmetry for visual table-slope cues (never handheld phone angle)
 * - Pre-drop countdown (`estimatedDropSec`) & live pre-spin pocket projection
 */
class ScreenMotionAnalyzer {
  private var prevLuma: IntArray? = null
  private var prevTimestampMs: Long = 0L
  private var prevOuterPeakAngleRad: Double? = null
  private var prevInnerPeakAngleRad: Double? = null

  private val outerEnergyHistory = ArrayDeque<Double>()
  private val innerEnergyHistory = ArrayDeque<Double>()
  private val outerRpmHistory = ArrayDeque<Double>()
  private val innerRpmHistory = ArrayDeque<Double>()

  private var prevBounceSignal: Double = 0.0
  private var lastBounceTimeMs: Long = 0L
  private var currentSpinBounces: Int = 0
  private var activeMotionFrames: Int = 0
  private var settledFrames: Int = 0

  fun reset() {
    prevLuma = null
    prevTimestampMs = 0L
    prevOuterPeakAngleRad = null
    prevInnerPeakAngleRad = null
    outerEnergyHistory.clear()
    innerEnergyHistory.clear()
    outerRpmHistory.clear()
    innerRpmHistory.clear()
    prevBounceSignal = 0.0
    lastBounceTimeMs = 0L
    currentSpinBounces = 0
    activeMotionFrames = 0
    settledFrames = 0
  }

  fun analyzeFrame(
    bitmap: Bitmap,
    predictionSnapshot: PredictionSnapshot? = null,
    timestampMs: Long = System.currentTimeMillis(),
  ): PhysicsTelemetrySnapshot {
    val grid = 48
    val scaled = Bitmap.createScaledBitmap(bitmap, grid, grid, true)
    val pixels = IntArray(grid * grid)
    scaled.getPixels(pixels, 0, grid, 0, 0, grid, grid)
    if (scaled !== bitmap) scaled.recycle()

    val luma =
      IntArray(pixels.size) { idx ->
        val c = pixels[idx]
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        (r * 30 + g * 59 + b * 11) / 100
      }

    val prev = prevLuma
    val dtSec =
      if (prevTimestampMs > 0L) ((timestampMs - prevTimestampMs).coerceIn(100L, 2000L) / 1000.0)
      else 0.45
    prevLuma = luma
    prevTimestampMs = timestampMs

    if (prev == null) {
      val initialTilt = TableTiltEstimator.inferFromWheelDistribution(predictionSnapshot)
      return PhysicsTelemetrySnapshot(
        tableTiltDeg = initialTilt.tiltDeg,
        tableTiltAzimuthDeg = initialTilt.azimuthDeg,
        tableTiltSummary = initialTilt.summary,
      )
    }

    var outerDiffSum = 0.0
    var outerCount = 0
    var innerDiffSum = 0.0
    var innerCount = 0
    var fretZoneDiffSum = 0.0
    var fretZoneCount = 0
    var edgeDiffSum = 0.0
    var edgeCount = 0

    var outerCos = 0.0
    var outerSin = 0.0
    var innerCos = 0.0
    var innerSin = 0.0

    // Measure rim quadrant asymmetry to spot downhill scatter side on screen
    var rimAsymCos = 0.0
    var rimAsymSin = 0.0

    val center = (grid - 1) * 0.5
    for (y in 0 until grid) {
      for (x in 0 until grid) {
        val dx = (x - center) / center
        val dy = (y - center) / center
        val rNorm = sqrt(dx * dx + dy * dy)
        val diff = abs(luma[y * grid + x] - prev[y * grid + x]) / 255.0
        val angle = atan2(dy, dx)

        if (abs(dx) > 0.78 && abs(dy) < 0.72) {
          edgeDiffSum += diff
          edgeCount++
        }

        when {
          rNorm in 0.48..0.95 -> {
            outerDiffSum += diff
            outerCount++
            if (diff > 0.05) {
              outerCos += diff * cos(angle)
              outerSin += diff * sin(angle)
            }
            if (rNorm in 0.48..0.68) {
              fretZoneDiffSum += diff
              fretZoneCount++
              rimAsymCos += diff * cos(angle)
              rimAsymSin += diff * sin(angle)
            }
          }
          rNorm in 0.14..0.48 -> {
            innerDiffSum += diff
            innerCount++
            if (diff > 0.04) {
              innerCos += diff * cos(angle)
              innerSin += diff * sin(angle)
            }
          }
        }
      }
    }

    val outerEnergy = if (outerCount > 0) (outerDiffSum / outerCount) * 4.8 else 0.0
    val innerEnergy = if (innerCount > 0) (innerDiffSum / innerCount) * 4.8 else 0.0
    val fretEnergy = if (fretZoneCount > 0) (fretZoneDiffSum / fretZoneCount) * 5.2 else 0.0
    val edgeEnergy = if (edgeCount > 0) (edgeDiffSum / edgeCount) * 4.8 else 0.0

    // Full-screen vertical scroll moves outer margins nearly as hard as the center ring
    val looksLikeFullScreenScroll = edgeEnergy > 0.08 && innerEnergy > 0.06 && (innerEnergy / edgeEnergy) < 1.55

    val instBallRpm =
      if (looksLikeFullScreenScroll) 0.0
      else estimateRingRpm(
        energy = outerEnergy,
        wCos = outerCos,
        wSin = outerSin,
        dtSec = dtSec,
        prevAngle = prevOuterPeakAngleRad,
        onUpdateAngle = { prevOuterPeakAngleRad = it },
        maxRpm = 92.0,
      )
    val instRotorRpm =
      if (looksLikeFullScreenScroll) 0.0
      else estimateRingRpm(
        energy = innerEnergy,
        wCos = innerCos,
        wSin = innerSin,
        dtSec = dtSec,
        prevAngle = prevInnerPeakAngleRad,
        onUpdateAngle = { prevInnerPeakAngleRad = it },
        maxRpm = 45.0,
      )

    if (looksLikeFullScreenScroll) {
      outerEnergyHistory.clear()
      innerEnergyHistory.clear()
      outerRpmHistory.clear()
      innerRpmHistory.clear()
    } else {
      outerEnergyHistory.addLast(outerEnergy.coerceIn(0.0, 1.0))
      if (outerEnergyHistory.size > 12) outerEnergyHistory.removeFirst()

      innerEnergyHistory.addLast(innerEnergy.coerceIn(0.0, 1.0))
      if (innerEnergyHistory.size > 12) innerEnergyHistory.removeFirst()

      outerRpmHistory.addLast(instBallRpm)
      if (outerRpmHistory.size > 8) outerRpmHistory.removeFirst()

      innerRpmHistory.addLast(instRotorRpm)
      if (innerRpmHistory.size > 8) innerRpmHistory.removeFirst()
    }

    val avgOuter = if (outerEnergyHistory.isEmpty()) 0.0 else outerEnergyHistory.average()
    val avgInner = if (innerEnergyHistory.isEmpty()) 0.0 else innerEnergyHistory.average()
    val recentOuter = outerEnergyHistory.toList().takeLast(4).let { if (it.isEmpty()) 0.0 else it.average() }
    val olderOuter = outerEnergyHistory.toList().dropLast(4).ifEmpty { listOf(recentOuter) }.average()

    val ballRpm = outerRpmHistory.toList().takeLast(4).let { if (it.isEmpty()) 0.0 else it.average() }
    val olderBallRpm = outerRpmHistory.toList().dropLast(4).ifEmpty { listOf(ballRpm) }.average()
    val rotorRpm = innerRpmHistory.toList().takeLast(4).let { if (it.isEmpty()) 0.0 else it.average() }

    val decelWindowSec = maxOf(0.5, (outerRpmHistory.size.coerceAtMost(4)) * dtSec)
    val ballDecelRpmPerSec = ((olderBallRpm - ballRpm) / decelWindowSec).coerceIn(-10.0, 25.0)

    val isSpinInMotion = !looksLikeFullScreenScroll && (avgOuter > 0.055 || avgInner > 0.045)
    if (isSpinInMotion) {
      if (settledFrames >= 3) {
        // Fresh spin began -> reset bounce counter for this new spin
        currentSpinBounces = 0
      }
      settledFrames = 0
      activeMotionFrames++
    } else {
      settledFrames++
      if (settledFrames >= 5) {
        activeMotionFrames = 0
      }
    }

    // Bounce / deflector jump detector: rising spike in deflector/fret zone energy
    val bounceSpike = (fretEnergy - prevBounceSignal)
    prevBounceSignal = prevBounceSignal * 0.65 + fretEnergy * 0.35
    if (
      isSpinInMotion &&
        bounceSpike > 0.065 &&
        fretEnergy > 0.14 &&
        timestampMs - lastBounceTimeMs >= 380L
    ) {
      currentSpinBounces++
      lastBounceTimeMs = timestampMs
    }

    val bounceImpulse =
      if (outerEnergyHistory.size >= 3) {
        val diffs = outerEnergyHistory.zipWithNext { a, b -> abs(b - a) }
        ((diffs.takeLast(4).average() * 3.5) + (fretEnergy * 0.45)).coerceIn(0.0, 1.0)
      } else {
        0.0
      }

    val decelPhaseDetected =
      isSpinInMotion && (recentOuter < olderOuter * 0.88 || ballDecelRpmPerSec > 1.0)

    val cyclePhase =
      when {
        !isSpinInMotion && activeMotionFrames == 0 -> SpinCyclePhase.IDLE
        !isSpinInMotion -> SpinCyclePhase.SETTLED
        decelPhaseDetected || (activeMotionFrames >= 4 && ballRpm in 10.0..34.0) ->
          SpinCyclePhase.PRE_DROP_DECEL
        else -> SpinCyclePhase.FAST_ORBIT
      }

    val ballLapMs = if (ballRpm > 1.0) 60_000.0 / ballRpm else 0.0
    val dropRpmThreshold = 14.0
    val estimatedDropSec =
      if (isSpinInMotion && ballRpm > dropRpmThreshold) {
        val effectiveDecel = maxOf(2.2, ballDecelRpmPerSec)
        ((ballRpm - dropRpmThreshold) / effectiveDecel).coerceIn(0.3, 12.0)
      } else {
        0.0
      }

    // Visual rim asymmetry -> rough screen-space tilt cue (used only until spin count builds)
    val rimMag = sqrt(rimAsymCos * rimAsymCos + rimAsymSin * rimAsymSin)
    val rimTiltDeg = ((rimMag / outerCount.coerceAtLeast(1)) * 18.0).coerceIn(0.0, 2.5)
    val rimAzimuth = (Math.toDegrees(atan2(rimAsymSin, rimAsymCos)) + 360.0) % 360.0
    val tiltEstimate =
      TableTiltEstimator.inferFromWheelDistribution(
        snapshot = predictionSnapshot,
        rimTiltDeg = rimTiltDeg,
        rimAzimuthDeg = rimAzimuth,
      )

    // Real-time pre-spin pocket projection combining rotor/ball phase & wheel bias before drop
    val liveKinematicTargetId =
      computeLivePreSpinTargetId(
        snapshot = predictionSnapshot,
        ballRpm = ballRpm,
        rotorRpm = rotorRpm,
        estimatedDropSec = estimatedDropSec,
        spinBounces = currentSpinBounces,
        isSpinInMotion = isSpinInMotion,
      )

    val speedLabel =
      when (cyclePhase) {
        SpinCyclePhase.IDLE -> "Idle"
        SpinCyclePhase.SETTLED -> "Settled"
        SpinCyclePhase.FAST_ORBIT ->
          if (ballRpm > 2.0) String.format("Fast %.1f RPM", ballRpm) else "Fast Orbit"
        SpinCyclePhase.PRE_DROP_DECEL ->
          if (ballRpm > 2.0) String.format("Drop %.1f RPM", ballRpm) else "Dropping"
      }

    return PhysicsTelemetrySnapshot(
      ballMotionEnergy = avgOuter.coerceIn(0.0, 1.0),
      rotorMotionEnergy = avgInner.coerceIn(0.0, 1.0),
      estimatedBallRpm = if (isSpinInMotion) ballRpm else 0.0,
      estimatedRotorRpm = if (isSpinInMotion) rotorRpm else 0.0,
      ballLapMs = if (isSpinInMotion) ballLapMs else 0.0,
      ballDecelRpmPerSec = if (isSpinInMotion) ballDecelRpmPerSec else 0.0,
      estimatedDropSec = estimatedDropSec,
      estimatedBallSpeedLabel = speedLabel,
      spinCyclePhase = cyclePhase,
      spinBounceCount = currentSpinBounces,
      bounceImpulseIndex = bounceImpulse,
      tableTiltDeg = tiltEstimate.tiltDeg,
      tableTiltAzimuthDeg = tiltEstimate.azimuthDeg,
      tableTiltSummary = tiltEstimate.summary,
      isSpinInMotion = isSpinInMotion,
      decelPhaseDetected = decelPhaseDetected,
      liveKinematicTargetId = liveKinematicTargetId,
    )
  }

  private fun estimateRingRpm(
    energy: Double,
    wCos: Double,
    wSin: Double,
    dtSec: Double,
    prevAngle: Double?,
    onUpdateAngle: (Double) -> Unit,
    maxRpm: Double,
  ): Double {
    if (energy <= 0.035 || (abs(wCos) + abs(wSin)) <= 1e-4) return 0.0
    val angle = atan2(wSin, wCos)
    onUpdateAngle(angle)
    if (prevAngle == null || dtSec !in 0.08..2.0) return 0.0
    var deltaRad = angle - prevAngle
    while (deltaRad > Math.PI) deltaRad -= 2.0 * Math.PI
    while (deltaRad < -Math.PI) deltaRad += 2.0 * Math.PI
    val revPerSec = abs(deltaRad) / (2.0 * Math.PI * dtSec)
    return (revPerSec * 60.0).coerceIn(0.0, maxRpm)
  }

  private fun computeLivePreSpinTargetId(
    snapshot: PredictionSnapshot?,
    ballRpm: Double,
    rotorRpm: Double,
    estimatedDropSec: Double,
    spinBounces: Int,
    isSpinInMotion: Boolean,
  ): Int? {
    snapshot ?: return null
    val baseCenter = snapshot.recommendedCenter
    if (!isSpinInMotion || ballRpm < 2.0) {
      return snapshot.topPockets.firstOrNull()?.pocket?.pocketId ?: baseCenter.pocketId
    }
    val pockets = WheelGeometry.pockets(snapshot.wheelType)
    val n = pockets.size
    val relRevsToDrop = ((ballRpm + rotorRpm) / 60.0) * estimatedDropSec
    val bounceScatterSteps = spinBounces * 2
    val predictedIdx = ((baseCenter.wheelIndex + (relRevsToDrop * n).toInt() + bounceScatterSteps) % n + n) % n
    return pockets[predictedIdx].pocketId
  }
}
