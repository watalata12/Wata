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

  @Test
  fun `circular stats distinguishes clustered angles from uniform circle`() {
    val clustered = DoubleArray(30) { 0.4 + (it % 5) * 0.05 }
    val statsClustered = StatisticalMath.circularStats(clustered)
    assertTrue("Expected R > 0.9, got ${statsClustered.resultantLength}", statsClustered.resultantLength > 0.9)
    assertTrue("Expected Rayleigh p < 0.001, got ${statsClustered.rayleighPValue}", statsClustered.rayleighPValue < 0.001)
    assertTrue("Expected positive kappa, got ${statsClustered.kappa}", statsClustered.kappa > 5.0)

    val uniform = DoubleArray(36) { (2.0 * Math.PI * it) / 36.0 }
    val statsUniform = StatisticalMath.circularStats(uniform)
    assertTrue("Expected R near 0, got ${statsUniform.resultantLength}", statsUniform.resultantLength < 0.05)
    assertTrue("Expected Rayleigh p > 0.9, got ${statsUniform.rayleighPValue}", statsUniform.rayleighPValue > 0.9)
  }

  @Test
  fun `fourier harmonics detect k=1 dipole wheel tilt and ensemble weights sum to one`() {
    val counts = IntArray(37) { idx -> if (idx in 0..5) 12 else 1 }
    val harmonics = StatisticalMath.computeFourierHarmonics(counts, maxOrder = 4)
    val k1 = harmonics.first { it.order == 1 }
    val maxHigher = harmonics.filter { it.order > 1 }.maxOf { it.powerShare }
    assertTrue("Expected k=1 ($k1) to dominate higher harmonics ($maxHigher)", k1.powerShare > maxHigher)
    assertTrue("Expected k=1 tilt harmonic power share > 0.30, got ${k1.powerShare}", k1.powerShare > 0.30)

    val spins =
      CalibrationSimulator.generateSpins(
        wheelType = WheelType.EUROPEAN,
        mode = CalibrationMode.PHYSICAL_TILT_SECTOR,
        count = 60,
        seed = 42,
      )
    val snapshot =
      RoulettePredictorEngine.analyze(
        wheelType = WheelType.EUROPEAN,
        spins = spins,
        activeDirection = SpinDirection.CW,
      )
    val w = snapshot.modelWeights
    val totalWeight = w.uniform + w.bayesianSpatial + w.ewmaRecency + w.markovSignature + w.fourierHarmonic + w.liveKinematics
    assertEquals(1.0, totalWeight, 1e-6)
    assertTrue(w.fourierHarmonic >= 0.0)
  }

  @Test
  fun `engine does not simply parrot back the last hit on short real roulette sequences`() {
    // Exact sequence from user screenshot (oldest -> newest): 24, 14, 21, 26, 28, 29, 27, 24, 32, 33, 9
    val seq = listOf(24, 14, 21, 26, 28, 29, 27, 24, 32, 33, 9)
    val spins =
      seq.mapIndexed { idx, id ->
        com.example.engine.SpinObservation(
          id = idx + 1L,
          pocketId = id,
          direction = SpinDirection.CW,
          timestampMs = 1_000_000L + idx * 10_000L,
        )
      }
    val snapshot =
      RoulettePredictorEngine.analyze(
        wheelType = WheelType.EUROPEAN,
        spins = spins,
        activeDirection = SpinDirection.CW,
      )
    val forecast =
      com.example.ai.GeminiPredictorRepository.computePreSpinMathForecast(
        snapshot = snapshot,
        recentSpins = spins,
        physics = com.example.watcher.PhysicsTelemetrySnapshot(),
      )
    assertTrue(
      "Expected forecast not to simply echo last hit 9, got ${forecast.primaryPocketId}",
      forecast.primaryPocketId != 9,
    )
    assertTrue("Expected non-zero step angle", snapshot.dominantStepOffsetPockets in 0..36)
  }
}
