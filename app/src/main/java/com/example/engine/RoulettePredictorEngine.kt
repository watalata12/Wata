package com.example.engine

import kotlin.math.abs
import kotlin.math.ln

data class PocketPrediction(
  val pocket: PocketInfo,
  val ensembleProb: Double,
  val bayesianProb: Double,
  val ewmaProb: Double,
  val markovProb: Double,
  val livePhysicsProb: Double,
  val observedCount: Int,
  val expectedCount: Double,
  val liftOverUniform: Double,
)

data class SectorStat(
  val sectorIndex: Int,
  val title: String,
  val pocketLabels: List<String>,
  val observedCount: Int,
  val expectedCount: Double,
  val observedShare: Double,
  val ensembleProb: Double,
  val zScore: Double,
)

data class OffsetBin(
  val offsetPockets: Int,
  val weight: Double,
  val observedHits: Int,
)

data class CallSectorStat(
  val callSector: CallSector,
  val probability: Double,
  val uniformProbability: Double,
  val lift: Double,
)

data class ModelWeights(
  val uniform: Double,
  val bayesianSpatial: Double,
  val ewmaRecency: Double,
  val markovSignature: Double,
  val liveKinematics: Double,
)

data class OutsideBetProbabilities(
  val redProb: Double,
  val blackProb: Double,
  val greenProb: Double,
  val evenProb: Double,
  val oddProb: Double,
  val lowProb: Double,
  val highProb: Double,
  val dozen1Prob: Double,
  val dozen2Prob: Double,
  val dozen3Prob: Double,
)

data class PredictionSnapshot(
  val wheelType: WheelType,
  val totalSpins: Int,
  val activeDirection: SpinDirection,
  val pocketPredictionsByIndex: List<PocketPrediction>,
  val topPockets: List<PocketPrediction>,
  val recommendedCenter: PocketInfo,
  val recommendedNeighbors: List<PocketInfo>,
  val neighborClusterProbability: Double,
  val recommendedCallSector: CallSectorStat,
  val callSectorStats: List<CallSectorStat>,
  val sectorStats: List<SectorStat>,
  val markovOffsetBins: List<OffsetBin>,
  val outsideBets: OutsideBetProbabilities,
  val chiSquarePocket: Double,
  val pValuePocket: Double,
  val chiSquareSector: Double,
  val pValueSector: Double,
  val shannonEntropy: Double,
  val maxEntropy: Double,
  val klDivergence: Double,
  val biasVerdict: BiasVerdict,
  val confidenceScore: Double,
  val walkForwardTop5HitRate: Double?,
  val walkForwardBaseline: Double,
  val evaluatedSpins: Int,
  val modelWeights: ModelWeights,
  val hasLiveKinematics: Boolean,
)

object RoulettePredictorEngine {

  private const val BAYESIAN_PRIOR_ALPHA = 2.0
  private const val SPATIAL_SIGMA = 1.35
  private const val SPATIAL_BLEND = 0.35
  private const val EWMA_DECAY = 0.94
  private const val MARKOV_SIGMA = 1.6

  fun analyze(
    wheelType: WheelType,
    spins: List<SpinObservation>,
    activeDirection: SpinDirection = spins.lastOrNull()?.direction ?: SpinDirection.CW,
    liveKinematics: LiveKinematicsEstimate? = null,
    includeWalkForward: Boolean = true,
  ): PredictionSnapshot {
    val pockets = WheelGeometry.pockets(wheelType)
    val n = pockets.size
    val totalSpins = spins.size
    val uniformProb = 1.0 / n.toDouble()

    // 1. Observed counts per wheel index
    val rawCounts = IntArray(n)
    for (spin in spins) {
      val idx = WheelGeometry.pocketById(wheelType, spin.pocketId).wheelIndex
      rawCounts[idx]++
    }

    // 2. Model 1: Bayesian Dirichlet-Multinomial + Spatial Gaussian Kernel Smoothing
    val bayesianProbs = computeBayesianSpatial(n, rawCounts, totalSpins)

    // 3. Model 2: EWMA Recency Decay
    val ewmaProbs = computeEwma(wheelType, n, spins)

    // 4. Model 3: First-Order Markov Angular Displacement (Dealer Signature)
    val (markovProbs, offsetBins) = computeMarkovSignature(wheelType, n, spins, activeDirection)

    // 5. Model 4: Live Physics Rotor-Ball Kinematics (if active)
    val liveProbs =
      if (liveKinematics != null) {
        computeLivePhysicsDistribution(n, liveKinematics)
      } else {
        DoubleArray(n) { uniformProb }
      }

    // 6. Statistical Bias Diagnostics (Chi-Square Pocket & 6-Sector + Entropy)
    val expectedPerPocket = if (totalSpins > 0) totalSpins * uniformProb else 0.0
    var chiSqPocket = 0.0
    if (totalSpins > 0) {
      for (c in rawCounts) {
        val diff = c - expectedPerPocket
        chiSqPocket += (diff * diff) / expectedPerPocket
      }
    }
    val pValuePocket =
      if (totalSpins >= 10) StatisticalMath.chiSquarePValue(chiSqPocket, n - 1) else 1.0

    val sectorCount = 6
    val sectorObserved = IntArray(sectorCount)
    val sectorPocketLists = List(sectorCount) { mutableListOf<PocketInfo>() }
    for (p in pockets) {
      val sIdx = WheelGeometry.sectorIndex(wheelType, p.wheelIndex, sectorCount)
      sectorPocketLists[sIdx].add(p)
      sectorObserved[sIdx] += rawCounts[p.wheelIndex]
    }
    var chiSqSector = 0.0
    if (totalSpins > 0) {
      for (s in 0 until sectorCount) {
        val expSector = totalSpins * (sectorPocketLists[s].size.toDouble() / n.toDouble())
        val diff = sectorObserved[s] - expSector
        chiSqSector += (diff * diff) / expSector
      }
    }
    val pValueSector =
      if (totalSpins >= 12) StatisticalMath.chiSquarePValue(chiSqSector, sectorCount - 1) else 1.0

    // 7. Adaptive Ensemble Weighting
    val weights = computeEnsembleWeights(totalSpins, pValuePocket, pValueSector, liveKinematics)
    val ensembleProbs =
      DoubleArray(n) { idx ->
        weights.uniform * uniformProb +
          weights.bayesianSpatial * bayesianProbs[idx] +
          weights.ewmaRecency * ewmaProbs[idx] +
          weights.markovSignature * markovProbs[idx] +
          weights.liveKinematics * liveProbs[idx]
      }.let { StatisticalMath.normalizeSimplex(it) }

    val entropy = StatisticalMath.shannonEntropy(ensembleProbs)
    val maxEntropy = ln(n.toDouble())
    val klDiv = StatisticalMath.klDivergenceFromUniform(ensembleProbs)

    // 8. Build PocketPredictions
    val pocketPredictions =
      pockets.mapIndexed { idx, pocket ->
        PocketPrediction(
          pocket = pocket,
          ensembleProb = ensembleProbs[idx],
          bayesianProb = bayesianProbs[idx],
          ewmaProb = ewmaProbs[idx],
          markovProb = markovProbs[idx],
          livePhysicsProb = liveProbs[idx],
          observedCount = rawCounts[idx],
          expectedCount = expectedPerPocket,
          liftOverUniform = ensembleProbs[idx] / uniformProb,
        )
      }

    val topPockets = pocketPredictions.sortedByDescending { it.ensembleProb }.take(5)

    // Best 5-pocket contiguous cluster (center ± 2 neighbors)
    var bestClusterCenter = pockets.first()
    var bestClusterProb = -1.0
    for (p in pockets) {
      val clusterProb =
        WheelGeometry.neighbors(wheelType, p.pocketId, radius = 2).sumOf { nb ->
          ensembleProbs[nb.wheelIndex]
        }
      if (clusterProb > bestClusterProb) {
        bestClusterProb = clusterProb
        bestClusterCenter = p
      }
    }
    val recommendedNeighbors = WheelGeometry.neighbors(wheelType, bestClusterCenter.pocketId, radius = 2)

    // Call Sector Stats
    val callSectorStats =
      CallSector.entries
        .map { cs ->
          val ids = WheelGeometry.pocketsInCallSector(cs)
          val matching = pocketPredictions.filter { it.pocket.pocketId in ids }
          val prob = matching.sumOf { it.ensembleProb }
          val unif = matching.size.toDouble() * uniformProb
          CallSectorStat(
            callSector = cs,
            probability = prob,
            uniformProbability = unif,
            lift = if (unif > 0) prob / unif else 1.0,
          )
        }
        .sortedByDescending { it.lift }

    val sectorStats =
      (0 until sectorCount).map { s ->
        val sectorPockets = sectorPocketLists[s]
        val obs = sectorObserved[s]
        val expCount = totalSpins * (sectorPockets.size.toDouble() / n.toDouble())
        val stdDev = kotlin.math.sqrt(maxOf(1e-9, expCount * (1.0 - sectorPockets.size.toDouble() / n)))
        val ensProb = sectorPockets.sumOf { ensembleProbs[it.wheelIndex] }
        SectorStat(
          sectorIndex = s,
          title = "Sector ${s + 1}",
          pocketLabels = sectorPockets.map { it.displayLabel },
          observedCount = obs,
          expectedCount = expCount,
          observedShare = if (totalSpins > 0) obs.toDouble() / totalSpins else sectorPockets.size.toDouble() / n,
          ensembleProb = ensProb,
          zScore = if (totalSpins > 0) (obs - expCount) / stdDev else 0.0,
        )
      }

    // Outside bets
    val outsideBets = computeOutsideBets(pocketPredictions)

    // Verdict & Confidence
    val minP = minOf(pValuePocket, pValueSector)
    val biasVerdict =
      when {
        totalSpins < 12 -> BiasVerdict.INSUFFICIENT_DATA
        minP < 0.05 -> BiasVerdict.SIGNIFICANT_BIAS
        minP < 0.20 -> BiasVerdict.WATCH_DRIFT
        else -> BiasVerdict.UNIFORM
      }

    val confidenceScore =
      computeConfidenceScore(totalSpins, minP, klDiv, liveKinematics)

    // Walk-Forward Backtest (causal)
    val (hitRate, evalCount) =
      if (includeWalkForward && totalSpins >= 15) {
        evaluateWalkForward(wheelType, spins)
      } else {
        null to 0
      }

    return PredictionSnapshot(
      wheelType = wheelType,
      totalSpins = totalSpins,
      activeDirection = activeDirection,
      pocketPredictionsByIndex = pocketPredictions,
      topPockets = topPockets,
      recommendedCenter = bestClusterCenter,
      recommendedNeighbors = recommendedNeighbors,
      neighborClusterProbability = bestClusterProb,
      recommendedCallSector = callSectorStats.first(),
      callSectorStats = callSectorStats,
      sectorStats = sectorStats,
      markovOffsetBins = offsetBins,
      outsideBets = outsideBets,
      chiSquarePocket = chiSqPocket,
      pValuePocket = pValuePocket,
      chiSquareSector = chiSqSector,
      pValueSector = pValueSector,
      shannonEntropy = entropy,
      maxEntropy = maxEntropy,
      klDivergence = klDiv,
      biasVerdict = biasVerdict,
      confidenceScore = confidenceScore,
      walkForwardTop5HitRate = hitRate,
      walkForwardBaseline = 5.0 / n.toDouble(),
      evaluatedSpins = evalCount,
      modelWeights = weights,
      hasLiveKinematics = liveKinematics != null,
    )
  }

  private fun computeBayesianSpatial(n: Int, rawCounts: IntArray, totalSpins: Int): DoubleArray {
    val smoothedCounts = DoubleArray(n)
    if (totalSpins > 0) {
      for (i in 0 until n) {
        var spatialSum = 0.0
        var kernelNorm = 0.0
        for (j in 0 until n) {
          val dist = WheelGeometry.circularDistance(n, i, j)
          if (dist <= 4) {
            val k = StatisticalMath.circularGaussianKernel(dist, SPATIAL_SIGMA)
            spatialSum += rawCounts[j] * k
            kernelNorm += k
          }
        }
        val localKernelCount = if (kernelNorm > 0) spatialSum / kernelNorm else rawCounts[i].toDouble()
        smoothedCounts[i] =
          (1.0 - SPATIAL_BLEND) * rawCounts[i].toDouble() + SPATIAL_BLEND * localKernelCount
      }
    }
    val posteriors =
      DoubleArray(n) { i ->
        (BAYESIAN_PRIOR_ALPHA + smoothedCounts[i]) / (n * BAYESIAN_PRIOR_ALPHA + totalSpins)
      }
    return StatisticalMath.normalizeSimplex(posteriors)
  }

  private fun computeEwma(wheelType: WheelType, n: Int, spins: List<SpinObservation>): DoubleArray {
    if (spins.isEmpty()) return DoubleArray(n) { 1.0 / n.toDouble() }
    val weights = DoubleArray(n) { 0.05 } // small Laplace floor
    var decay = 1.0
    for (idx in spins.indices.reversed()) {
      val wheelIdx = WheelGeometry.pocketById(wheelType, spins[idx].pocketId).wheelIndex
      weights[wheelIdx] += decay
      // mild neighbor spread
      val prev = (wheelIdx - 1 + n) % n
      val next = (wheelIdx + 1) % n
      weights[prev] += decay * 0.2
      weights[next] += decay * 0.2
      decay *= EWMA_DECAY
    }
    return StatisticalMath.normalizeSimplex(weights)
  }

  private fun computeMarkovSignature(
    wheelType: WheelType,
    n: Int,
    spins: List<SpinObservation>,
    activeDirection: SpinDirection,
  ): Pair<DoubleArray, List<OffsetBin>> {
    val offsetCounts = IntArray(n)
    val offsetScores = DoubleArray(n) { 0.35 } // uniform Laplace prior

    for (i in 1 until spins.size) {
      val prevSpin = spins[i - 1]
      val currSpin = spins[i]
      val prevIdx = WheelGeometry.pocketById(wheelType, prevSpin.pocketId).wheelIndex
      val currIdx = WheelGeometry.pocketById(wheelType, currSpin.pocketId).wheelIndex
      val offset =
        if (currSpin.direction == SpinDirection.CW) {
          (currIdx - prevIdx + n) % n
        } else {
          (prevIdx - currIdx + n) % n
        }
      offsetCounts[offset]++

      val directionMatchWeight = if (currSpin.direction == activeDirection) 1.0 else 0.35
      for (d in 0 until n) {
        val dist = WheelGeometry.circularDistance(n, d, offset)
        if (dist <= 4) {
          offsetScores[d] += directionMatchWeight * StatisticalMath.circularGaussianKernel(dist, MARKOV_SIGMA)
        }
      }
    }

    val offsetProbs = StatisticalMath.normalizeSimplex(offsetScores)
    val bins =
      (0 until n).map { d ->
        OffsetBin(offsetPockets = d, weight = offsetProbs[d], observedHits = offsetCounts[d])
      }

    if (spins.isEmpty()) {
      return DoubleArray(n) { 1.0 / n.toDouble() } to bins
    }

    val lastIdx = WheelGeometry.pocketById(wheelType, spins.last().pocketId).wheelIndex
    val predicted = DoubleArray(n)
    for (d in 0 until n) {
      val targetIdx =
        if (activeDirection == SpinDirection.CW) {
          (lastIdx + d) % n
        } else {
          (lastIdx - d + n) % n
        }
      predicted[targetIdx] = offsetProbs[d]
    }
    return StatisticalMath.normalizeSimplex(predicted) to bins
  }

  private fun computeLivePhysicsDistribution(
    n: Int,
    kinematics: LiveKinematicsEstimate,
  ): DoubleArray {
    val probs = DoubleArray(n)
    val center = kinematics.predictedWheelIndex
    val sigma = kinematics.scatterSigmaPockets.coerceIn(1.2, 6.0)
    for (i in 0 until n) {
      val rawDist = abs(i - center)
      val circDist = minOf(rawDist, n - rawDist)
      probs[i] = kotlin.math.exp(-(circDist * circDist) / (2.0 * sigma * sigma))
    }
    return StatisticalMath.normalizeSimplex(probs)
  }

  private fun computeEnsembleWeights(
    totalSpins: Int,
    pValuePocket: Double,
    pValueSector: Double,
    liveKinematics: LiveKinematicsEstimate?,
  ): ModelWeights {
    val sampleMaturity = totalSpins / (totalSpins + 25.0)
    val biasSignal = (1.0 - minOf(pValuePocket, pValueSector)).coerceIn(0.05, 0.95)
    val statStrength = (0.25 + 0.75 * sampleMaturity) * (0.45 + 0.55 * biasSignal)

    return if (liveKinematics != null) {
      val liveWeight = (0.35 + 0.25 * liveKinematics.confidence).coerceIn(0.35, 0.60)
      val rem = 1.0 - liveWeight
      ModelWeights(
        uniform = rem * (1.0 - statStrength) * 0.35,
        bayesianSpatial = rem * (0.45 * statStrength + 0.20),
        ewmaRecency = rem * 0.20,
        markovSignature = rem * (0.25 * statStrength + 0.05),
        liveKinematics = liveWeight,
      )
    } else {
      val uniformW = (1.0 - statStrength) * 0.40
      val bayesW = 0.48 * statStrength + 0.25
      val ewmaW = 0.22 * statStrength + 0.15
      val markovW = 0.30 * statStrength + 0.10
      val sum = uniformW + bayesW + ewmaW + markovW
      ModelWeights(
        uniform = uniformW / sum,
        bayesianSpatial = bayesW / sum,
        ewmaRecency = ewmaW / sum,
        markovSignature = markovW / sum,
        liveKinematics = 0.0,
      )
    }
  }

  private fun computeOutsideBets(predictions: List<PocketPrediction>): OutsideBetProbabilities {
    var red = 0.0
    var black = 0.0
    var green = 0.0
    var even = 0.0
    var odd = 0.0
    var low = 0.0
    var high = 0.0
    var d1 = 0.0
    var d2 = 0.0
    var d3 = 0.0

    for (item in predictions) {
      val p = item.ensembleProb
      val id = item.pocket.pocketId
      when (item.pocket.color) {
        PocketColor.RED -> red += p
        PocketColor.BLACK -> black += p
        PocketColor.GREEN -> green += p
      }
      if (id in 1..36) {
        if (id % 2 == 0) even += p else odd += p
        if (id <= 18) low += p else high += p
        when ((id - 1) / 12) {
          0 -> d1 += p
          1 -> d2 += p
          else -> d3 += p
        }
      }
    }
    return OutsideBetProbabilities(
      redProb = red,
      blackProb = black,
      greenProb = green,
      evenProb = even,
      oddProb = odd,
      lowProb = low,
      highProb = high,
      dozen1Prob = d1,
      dozen2Prob = d2,
      dozen3Prob = d3,
    )
  }

  private fun computeConfidenceScore(
    totalSpins: Int,
    minPValue: Double,
    klDivergence: Double,
    liveKinematics: LiveKinematicsEstimate?,
  ): Double {
    val sampleComponent = (totalSpins / (totalSpins + 30.0)) * 35.0
    val chiComponent = ((1.0 - minPValue).coerceIn(0.0, 1.0)) * 40.0
    val klComponent = (klDivergence * 180.0).coerceIn(0.0, 25.0)
    val liveBonus = (liveKinematics?.confidence ?: 0.0) * 30.0
    return (sampleComponent + chiComponent + klComponent + liveBonus).coerceIn(5.0, 96.0)
  }

  private fun evaluateWalkForward(
    wheelType: WheelType,
    spins: List<SpinObservation>,
  ): Pair<Double, Int> {
    val warmup = 10
    if (spins.size <= warmup) return 0.0 to 0
    var hits = 0
    var evaluated = 0
    val step = if (spins.size > 120) 2 else 1
    for (t in warmup until spins.size step step) {
      val prefix = spins.subList(0, t)
      val snap =
        analyze(
          wheelType = wheelType,
          spins = prefix,
          activeDirection = spins[t].direction,
          liveKinematics = null,
          includeWalkForward = false,
        )
      val top5Ids = snap.topPockets.map { it.pocket.pocketId }.toSet()
      if (spins[t].pocketId in top5Ids) {
        hits++
      }
      evaluated++
    }
    val rate = if (evaluated > 0) hits.toDouble() / evaluated.toDouble() else 0.0
    return rate to evaluated
  }
}

object LiveKinematicsCalculator {
  private const val CRITICAL_DROP_RPM = 18.0

  /**
   * Computes live rotor & ball kinematics from recent timestamped taps.
   *
   * @param wheelZeroTapTimesMs timestamps when pocket '0' passed reference marker
   * @param ballLapTapTimesMs timestamps when the ball passed reference marker
   * @param referenceMarkerWheelIndex pocket wheel index aligned with reference marker at last zero tap
   * @param pocketCount 37 or 38
   * @param ballOppositeRotor true if ball orbits counter to rotor (standard casino spin)
   * @param nowMs current epoch millis
   */
  fun estimate(
    wheelZeroTapTimesMs: List<Long>,
    ballLapTapTimesMs: List<Long>,
    pocketCount: Int,
    ballOppositeRotor: Boolean = true,
    nowMs: Long = System.currentTimeMillis(),
  ): LiveKinematicsEstimate? {
    if (wheelZeroTapTimesMs.size < 2 || ballLapTapTimesMs.size < 3) return null

    // Compute rotor RPM from average of last up to 3 intervals
    val wheelIntervals =
      wheelZeroTapTimesMs.takeLast(4).zipWithNext { a, b -> (b - a).toDouble() }.filter { it > 350.0 }
    if (wheelIntervals.isEmpty()) return null
    val avgWheelRevMs = wheelIntervals.average()
    val wheelRpm = 60_000.0 / avgWheelRevMs

    // Compute ball lap intervals -> instantaneous RPM per lap + linear deceleration
    val ballIntervals =
      ballLapTapTimesMs.takeLast(5).zipWithNext { a, b -> (b - a).toDouble() }.filter { it in 220.0..4500.0 }
    if (ballIntervals.size < 2) return null

    val lapRpms = ballIntervals.map { 60_000.0 / it }
    val lapMidTimesSec =
      ballLapTapTimesMs.takeLast(ballIntervals.size + 1).zipWithNext { a, b -> ((a + b) * 0.5) / 1000.0 }

    // Linear regression of ball RPM vs time to estimate deceleration (RPM/sec)
    val n = lapRpms.size
    val meanT = lapMidTimesSec.average()
    val meanRpm = lapRpms.average()
    var num = 0.0
    var den = 0.0
    for (i in 0 until n) {
      val dt = lapMidTimesSec[i] - meanT
      num += dt * (lapRpms[i] - meanRpm)
      den += dt * dt
    }
    val slope = if (den > 1e-6) num / den else -3.5
    val decelRpmPerSec = (-slope).coerceIn(1.2, 18.0)

    val latestBallRpm = lapRpms.last()
    val elapsedSinceLastBallTapSec = ((nowMs - ballLapTapTimesMs.last()).coerceAtLeast(0L)) / 1000.0
    val currentBallRpm = (latestBallRpm - decelRpmPerSec * elapsedSinceLastBallTapSec).coerceAtLeast(CRITICAL_DROP_RPM)
    val remainingDropSec = ((currentBallRpm - CRITICAL_DROP_RPM) / decelRpmPerSec).coerceIn(0.0, 14.0)

    // Rotor revolutions from last zero-pass tap to predicted drop time
    val dropTimestampMs = nowMs + (remainingDropSec * 1000.0).toLong()
    val rotorElapsedSec = (dropTimestampMs - wheelZeroTapTimesMs.last()) / 1000.0
    val rotorRevFraction = (rotorElapsedSec * (wheelRpm / 60.0)) % 1.0

    // Ball position at drop relative to reference marker (usually drops near deflector under marker)
    val ballRevsToDrop = ((currentBallRpm + CRITICAL_DROP_RPM) * 0.5 / 60.0) * remainingDropSec
    val ballPhaseFraction = ballRevsToDrop % 1.0

    val relativeFraction =
      if (ballOppositeRotor) {
        (ballPhaseFraction - rotorRevFraction + 1.0) % 1.0
      } else {
        (ballPhaseFraction + rotorRevFraction) % 1.0
      }

    // Add calibrated 2.5-pocket forward scatter offset after deflector strike
    val predictedIdx = ((relativeFraction * pocketCount) + 2.5) % pocketCount
    val scatterSigma = (1.6 + remainingDropSec * 0.16).coerceIn(1.6, 3.8)
    val confidence =
      ((wheelIntervals.size.coerceAtMost(3) / 3.0) * 0.4 +
        (ballIntervals.size.coerceAtMost(4) / 4.0) * 0.6).coerceIn(0.2, 0.95)

    return LiveKinematicsEstimate(
      wheelRpm = wheelRpm,
      ballRpm = currentBallRpm,
      ballDecelRpmPerSec = decelRpmPerSec,
      estimatedDropSec = remainingDropSec,
      predictedWheelIndex = predictedIdx,
      scatterSigmaPockets = scatterSigma,
      confidence = confidence,
    )
  }
}
