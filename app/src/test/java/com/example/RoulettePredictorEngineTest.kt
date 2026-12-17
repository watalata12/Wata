package com.example

import com.example.engine.BiasVerdict
import com.example.engine.CalibrationMode
import com.example.engine.CalibrationSimulator
import com.example.engine.LiveKinematicsCalculator
import com.example.engine.RoulettePredictorEngine
import com.example.engine.SpinDirection
import com.example.engine.StatisticalMath
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RoulettePredictorEngineTest {

  @Test
  fun `wheel geometry pocket counts and neighbor wrap around are accurate`() {
    assertEquals(37, WheelGeometry.pockets(WheelType.EUROPEAN).size)
    assertEquals(38, WheelGeometry.pockets(WheelType.AMERICAN).size)

    val neighbors = WheelGeometry.neighbors(WheelType.EUROPEAN, centerPocketId = 0, radius = 2)
    assertEquals(listOf(3, 26, 0, 32, 15), neighbors.map { it.pocketId })
  }

  @Test
  fun `chi square p value matches standard distribution critical values`() {
    // df = 5, chiSq = 11.0705 -> p ~ 0.05
    val pAt05 = StatisticalMath.chiSquarePValue(11.0705, 5)
    assertTrue("Expected p near 0.05, got $pAt05", abs(pAt05 - 0.05) < 0.002)

    // Uniform zero chiSq -> p = 1.0
    assertEquals(1.0, StatisticalMath.chiSquarePValue(0.0, 5), 1e-6)
  }

  @Test
  fun `ensemble detects physical tilt bias and beats uniform baseline`() {
    val spins =
      CalibrationSimulator.generateSpins(
        wheelType = WheelType.EUROPEAN,
        mode = CalibrationMode.PHYSICAL_TILT_SECTOR,
        count = 120,
        seed = 99,
      )
    val snapshot =
      RoulettePredictorEngine.analyze(
        wheelType = WheelType.EUROPEAN,
        spins = spins,
        activeDirection = SpinDirection.CW,
      )

    assertEquals(BiasVerdict.SIGNIFICANT_BIAS, snapshot.biasVerdict)
    assertTrue("Expected pValueSector < 0.05, got ${snapshot.pValueSector}", snapshot.pValueSector < 0.05)
    val sumProb = snapshot.pocketPredictionsByIndex.sumOf { it.ensembleProb }
    assertEquals(1.0, sumProb, 1e-6)

    val hitRate = snapshot.walkForwardTop5HitRate ?: 0.0
    assertTrue(
      "Expected walk-forward hit rate ($hitRate) > baseline (${snapshot.walkForwardBaseline})",
      hitRate > snapshot.walkForwardBaseline,
    )
  }

  @Test
  fun `markov model captures dealer signature offset`() {
    val spins =
      CalibrationSimulator.generateSpins(
        wheelType = WheelType.EUROPEAN,
        mode = CalibrationMode.DEALER_SIGNATURE,
        count = 100,
        seed = 7,
      )
    val snapshot =
      RoulettePredictorEngine.analyze(
        wheelType = WheelType.EUROPEAN,
        spins = spins,
        activeDirection = SpinDirection.CW,
      )
    val hitRate = snapshot.walkForwardTop5HitRate ?: 0.0
    assertTrue(
      "Expected Markov dealer signature walk-forward hit rate ($hitRate) > baseline (${snapshot.walkForwardBaseline})",
      hitRate > snapshot.walkForwardBaseline * 1.3,
    )
  }

  @Test
  fun `live kinematics calculator estimates valid rotor rpm and drop window`() {
    val base = 1_000_000L
    // Rotor at 24 RPM -> 2500ms per rev
    val wheelTaps = listOf(base, base + 2500L, base + 5000L)
    // Ball decelerating: 700ms, 820ms, 980ms, 1200ms
    val ballTaps = listOf(base + 1000L, base + 1700L, base + 2520L, base + 3500L, base + 4700L)

    val estimate =
      LiveKinematicsCalculator.estimate(
        wheelZeroTapTimesMs = wheelTaps,
        ballLapTapTimesMs = ballTaps,
        pocketCount = 37,
        ballOppositeRotor = true,
        nowMs = base + 4850L,
      )

    assertNotNull(estimate)
    estimate!!
    assertEquals(24.0, estimate.wheelRpm, 0.2)
    assertTrue(estimate.estimatedDropSec > 0.0)
    assertTrue(estimate.predictedWheelIndex in 0.0..37.0)
  }
}
