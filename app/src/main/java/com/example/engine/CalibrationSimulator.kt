package com.example.engine

import kotlin.math.exp
import kotlin.random.Random

enum class CalibrationMode {
  PHYSICAL_TILT_SECTOR,
  DEALER_SIGNATURE,
}

/**
 * Generates explicitly tagged simulation-test datasets with known physical wheel tilt
 * or dealer release signatures so users can validate the ML bias detector and Chi-Square
 * significance tests on demand.
 */
object CalibrationSimulator {
  fun generateSpins(
    wheelType: WheelType,
    mode: CalibrationMode,
    count: Int = 90,
    seed: Int = 42,
  ): List<SpinObservation> {
    val rng = Random(seed + count)
    val pockets = WheelGeometry.pockets(wheelType)
    val n = pockets.size
    val result = mutableListOf<SpinObservation>()

    when (mode) {
      CalibrationMode.PHYSICAL_TILT_SECTOR -> {
        // Tilt centered around pocket index 12 (around 13/36/11 zone on EU wheel)
        val tiltCenterIdx = 12
        val weights =
          DoubleArray(n) { idx ->
            val d = WheelGeometry.circularDistance(n, idx, tiltCenterIdx).toDouble()
            1.0 + 2.8 * exp(-(d * d) / (2.0 * 2.4 * 2.4))
          }
        val totalW = weights.sum()
        repeat(count) { i ->
          var r = rng.nextDouble() * totalW
          var chosen = 0
          for (idx in 0 until n) {
            r -= weights[idx]
            if (r <= 0.0) {
              chosen = idx
              break
            }
          }
          val dir = if (i % 2 == 0) SpinDirection.CW else SpinDirection.CCW
          result.add(SpinObservation(pocketId = pockets[chosen].pocketId, direction = dir))
        }
      }

      CalibrationMode.DEALER_SIGNATURE -> {
        // Consistent angular displacement ~11 pockets in spin direction ± 2 pockets noise
        var currentIdx = rng.nextInt(n)
        val targetDelta = 11
        repeat(count) { i ->
          val dir = if (i % 2 == 0) SpinDirection.CW else SpinDirection.CCW
          val noise =
            when (rng.nextInt(10)) {
              0, 1 -> -2
              2, 3 -> -1
              4, 5, 6 -> 0
              7, 8 -> 1
              else -> 2
            }
          val step =
            if (rng.nextDouble() < 0.72) {
              targetDelta + noise
            } else {
              rng.nextInt(n)
            }
          currentIdx =
            if (dir == SpinDirection.CW) {
              (currentIdx + step + n) % n
            } else {
              (currentIdx - step + n) % n
            }
          result.add(
            SpinObservation(
              pocketId = pockets[currentIdx].pocketId,
              direction = dir,
              wheelRpm = 24.0 + rng.nextDouble(-1.2, 1.2),
            )
          )
        }
      }
    }
    return result
  }
}
