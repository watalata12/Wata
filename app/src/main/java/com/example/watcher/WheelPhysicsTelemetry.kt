package com.example.watcher

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

data class PhysicsTelemetrySnapshot(
  val ballMotionEnergy: Double = 0.0,
  val rotorMotionEnergy: Double = 0.0,
  val estimatedBallSpeedLabel: String = "Idle",
  val bounceImpulseIndex: Double = 0.0,
  val tableTiltDeg: Double = 0.0,
  val tableTiltAzimuthDeg: Double = 0.0,
  val isSpinInMotion: Boolean = false,
  val decelPhaseDetected: Boolean = false,
)

/**
 * Reads live device/table inclination using Android's gravity / accelerometer sensor.
 */
class TableTiltSensor(context: Context) : SensorEventListener {
  private val sensorManager = context.getSystemService(SensorManager::class.java)
  private val sensor: Sensor? =
    sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
      ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

  @Volatile
  var latestTiltDeg: Double = 0.0
    private set

  @Volatile
  var latestAzimuthDeg: Double = 0.0
    private set

  fun start() {
    val s = sensor ?: return
    sensorManager?.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
  }

  fun stop() {
    sensorManager?.unregisterListener(this)
  }

  override fun onSensorChanged(event: SensorEvent) {
    val x = event.values.getOrNull(0)?.toDouble() ?: return
    val y = event.values.getOrNull(1)?.toDouble() ?: return
    val z = event.values.getOrNull(2)?.toDouble() ?: return
    val mag = sqrt(x * x + y * y + z * z)
    if (mag < 1e-3) return

    // Tilt away from flat horizontal table surface
    val cosTilt = (abs(z) / mag).coerceIn(-1.0, 1.0)
    latestTiltDeg = Math.toDegrees(kotlin.math.acos(cosTilt))
    latestAzimuthDeg = (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

/**
 * Compares consecutive screen frames on a compact 48x48 luminance grid to quantify
 * outer-track ball motion, inner-rotor motion, deceleration slope, and bounce spikes.
 */
class ScreenMotionAnalyzer {
  private var prevLuma: IntArray? = null
  private val outerEnergyHistory = ArrayDeque<Double>()
  private val innerEnergyHistory = ArrayDeque<Double>()

  fun reset() {
    prevLuma = null
    outerEnergyHistory.clear()
    innerEnergyHistory.clear()
  }

  fun analyzeFrame(
    bitmap: Bitmap,
    tableTiltDeg: Double,
    tableTiltAzimuthDeg: Double,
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
    prevLuma = luma
    if (prev == null) {
      return PhysicsTelemetrySnapshot(
        tableTiltDeg = tableTiltDeg,
        tableTiltAzimuthDeg = tableTiltAzimuthDeg,
      )
    }

    var outerDiffSum = 0.0
    var outerCount = 0
    var innerDiffSum = 0.0
    var innerCount = 0

    val center = (grid - 1) * 0.5
    for (y in 0 until grid) {
      for (x in 0 until grid) {
        val dx = (x - center) / center
        val dy = (y - center) / center
        val rNorm = sqrt(dx * dx + dy * dy)
        val diff = abs(luma[y * grid + x] - prev[y * grid + x]) / 255.0
        if (rNorm in 0.45..0.95) {
          outerDiffSum += diff
          outerCount++
        } else if (rNorm < 0.45) {
          innerDiffSum += diff
          innerCount++
        }
      }
    }

    val outerEnergy = if (outerCount > 0) (outerDiffSum / outerCount) * 4.5 else 0.0
    val innerEnergy = if (innerCount > 0) (innerDiffSum / innerCount) * 4.5 else 0.0

    outerEnergyHistory.addLast(outerEnergy.coerceIn(0.0, 1.0))
    if (outerEnergyHistory.size > 12) outerEnergyHistory.removeFirst()

    innerEnergyHistory.addLast(innerEnergy.coerceIn(0.0, 1.0))
    if (innerEnergyHistory.size > 12) innerEnergyHistory.removeFirst()

    val avgOuter = outerEnergyHistory.average()
    val avgInner = innerEnergyHistory.average()
    val recentOuter = outerEnergyHistory.toList().takeLast(4).average()
    val olderOuter = outerEnergyHistory.toList().dropLast(4).ifEmpty { listOf(recentOuter) }.average()

    // Bounce / deflector jump impulse = high-frequency jitter above recent baseline
    val bounceImpulse =
      if (outerEnergyHistory.size >= 3) {
        val diffs = outerEnergyHistory.zipWithNext { a, b -> abs(b - a) }
        (diffs.takeLast(4).average() * 4.0).coerceIn(0.0, 1.0)
      } else {
        0.0
      }

    val isSpinInMotion = avgOuter > 0.045 || avgInner > 0.035
    val decelPhaseDetected = isSpinInMotion && recentOuter < olderOuter * 0.85

    val speedLabel =
      when {
        !isSpinInMotion -> "Settled"
        recentOuter > 0.25 -> "Fast Orbit"
        decelPhaseDetected -> "Decelerating / Drop"
        else -> "Spinning"
      }

    return PhysicsTelemetrySnapshot(
      ballMotionEnergy = avgOuter.coerceIn(0.0, 1.0),
      rotorMotionEnergy = avgInner.coerceIn(0.0, 1.0),
      estimatedBallSpeedLabel = speedLabel,
      bounceImpulseIndex = bounceImpulse,
      tableTiltDeg = tableTiltDeg,
      tableTiltAzimuthDeg = tableTiltAzimuthDeg,
      isSpinInMotion = isSpinInMotion,
      decelPhaseDetected = decelPhaseDetected,
    )
  }
}
