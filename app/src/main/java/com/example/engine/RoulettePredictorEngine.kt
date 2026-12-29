package com.example.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class PocketPrediction(
  val pocket: PocketInfo,
  val ensembleProb: Double,
  val bayesianProb: Double,
  val ewmaProb: Double,
  val markovProb: Double,
  val fourierProb: Double,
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
  val fourierHarmonic: Double,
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

data class SpeedOffsetModel(
  val sampleCount: Int,
  val avgWheelRpm: Double,
  val avgBallLapMs: Double,
  val predictedOffsetPockets: Double?,
  val offsetCorrelation: Double,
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
  val walkForwardTop1HitRate: Double?,
  val walkForwardTop5HitRate: Double?,
  val walkForwardBaseline: Double,
  val evaluatedSpins: Int,
  val modelWeights: ModelWeights,
  val hasLiveKinematics: Boolean,
  // Real circular geometry & round-circle transition metrics
  val wheelCircularStats: CircularStats,
  val stepCircularStats: CircularStats,
  val fourierHarmonics: List<FourierHarmonic>,
  val dominantStepOffsetPockets: Int,
  val dominantStepAngleDeg: Double,
  val speedOffsetModel: SpeedOffsetModel,
  val repeatHitCount: Int,
  val lastPocketId: Int?,
  val lastStepPockets: Int?,
)

object RoulettePredictorEngine {

  private const val BAYESIAN_PRIOR_ALPHA = 2.0
  private const val SPATIAL_SIGMA = 1.35
  private const val SPATIAL_BLEND = 0.35
  private const val EWMA_DECAY = 0.94
  private const val MARKOV_SIGMA = 1.45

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

    // 1. Observed counts per wheel index + hit angles in radians
    val rawCounts = IntArray(n)
    val hitAngles = DoubleArray(totalSpins)
    var repeatHits = 0
    for (i in spins.indices) {
      val idx = WheelGeometry.pocketById(wheelType, spins[i].pocketId).wheelIndex
      rawCounts[idx]++
      hitAngles[i] = (2.0 * PI * idx.toDouble()) / n.toDouble()
      if (i > 0 && spins[i].pocketId == spins[i - 1].pocketId) {
        repeatHits++
      }
    }

    // 2. Real Circular Geometry & DFT Fourier Harmonics (wheel angle / tilt / oval wear)
    val wheelCircular = StatisticalMath.circularStats(hitAngles)
    val harmonics = StatisticalMath.computeFourierHarmonics(rawCounts, maxOrder = 4)
    val fourierProbs = computeFourierDistribution(n, rawCounts, totalSpins, harmonics)

    // 3. Model 1: Bayesian Dirichlet-Multinomial + Spatial Gaussian Kernel Smoothing
    val bayesianProbs = computeBayesianSpatial(n, rawCounts, totalSpins)

    // 4. Model 2: EWMA Recency Decay (smooth arc momentum — never blindly echoes back the last hit)
    val ewmaProbs = computeEwma(wheelType, n, spins, repeatHits)

    // 5. Model 3: Circular-Markov Angular Displacement (round-circle step delta + speed regression)
    val (markovProbs, offsetBins, stepCircular, speedModel, lastStep) =
      computeMarkovAndSpeedModel(wheelType, n, spins, activeDirection, liveKinematics)

    // 6. Model 4: Live Physics Rotor-Ball Kinematics (only when actively calibrated via taps)
    val liveProbs =
      if (liveKinematics != null) {
        computeLivePhysicsDistribution(n, liveKinematics)
      } else {
        DoubleArray(n) { uniformProb }
      }

    // 7. Statistical Bias Diagnostics (Chi-Square Pocket & 6-Sector + Rayleigh + Entropy)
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

    // 8. Adaptive Ensemble Weighting (automatically lifts Markov when dealer step signature is strong,
    //    and lifts Fourier/Bayesian when wheel-angle clustering is statistically significant!)
    val weights =
      computeEnsembleWeights(
        totalSpins = totalSpins,
        pValuePocket = pValuePocket,
        pValueSector = pValueSector,
        rayleighP = wheelCircular.rayleighPValue,
        stepRayleighP = stepCircular.rayleighPValue,
        liveKinematics = liveKinematics,
      )
    val ensembleProbs =
      DoubleArray(n) { idx ->
        weights.uniform * uniformProb +
          weights.bayesianSpatial * bayesianProbs[idx] +
          weights.ewmaRecency * ewmaProbs[idx] +
          weights.markovSignature * markovProbs[idx] +
          weights.fourierHarmonic * fourierProbs[idx] +
          weights.liveKinematics * liveProbs[idx]
      }.let { StatisticalMath.normalizeSimplex(it) }

    val entropy = StatisticalMath.shannonEntropy(ensembleProbs)
    val maxEntropy = ln(n.toDouble())
    val klDiv = StatisticalMath.klDivergenceFromUniform(ensembleProbs)

    // 9. Build PocketPredictions
    val pocketPredictions =
      pockets.mapIndexed { idx, pocket ->
        PocketPrediction(
          pocket = pocket,
          ensembleProb = ensembleProbs[idx],
          bayesianProb = bayesianProbs[idx],
          ewmaProb = ewmaProbs[idx],
          markovProb = markovProbs[idx],
          fourierProb = fourierProbs[idx],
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
        val stdDev = sqrt(maxOf(1e-9, expCount * (1.0 - sectorPockets.size.toDouble() / n)))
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

    // Honest statistical verdict combining Chi-Square & Rayleigh circular tests
    val minP =
      if (totalSpins >= 12) {
        minOf(pValuePocket, pValueSector, wheelCircular.rayleighPValue, stepCircular.rayleighPValue)
      } else {
        1.0
      }
    val biasVerdict =
      when {
        totalSpins < 12 -> BiasVerdict.INSUFFICIENT_DATA
        minP < 0.05 -> BiasVerdict.SIGNIFICANT_BIAS
        minP < 0.20 -> BiasVerdict.WATCH_DRIFT
        else -> BiasVerdict.UNIFORM
      }

    val confidenceScore = computeConfidenceScore(totalSpins, minP, klDiv, liveKinematics)

    // True Causal Walk-Forward Backtest (Top-1 and Top-5 strictly out-of-sample)
    val (top1Rate, top5Rate, evalCount) =
      if (includeWalkForward && totalSpins >= 15) {
        evaluateWalkForward(wheelType, spins)
      } else {
        Triple(null, null, 0)
      }

    val dominantOffset = offsetBins.maxByOrNull { it.weight }?.offsetPockets ?: 0
    val dominantStepAngleDeg = (dominantOffset.toDouble() / n.toDouble()) * 360.0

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
      walkForwardTop1HitRate = top1Rate,
      walkForwardTop5HitRate = top5Rate,
      walkForwardBaseline = 5.0 / n.toDouble(),
      evaluatedSpins = evalCount,
      modelWeights = weights,
      hasLiveKinematics = liveKinematics != null,
      wheelCircularStats = wheelCircular,
      stepCircularStats = stepCircular,
      fourierHarmonics = harmonics,
      dominantStepOffsetPockets = dominantOffset,
      dominantStepAngleDeg = dominantStepAngleDeg,
      speedOffsetModel = speedModel,
      repeatHitCount = repeatHits,
      lastPocketId = spins.lastOrNull()?.pocketId,
      lastStepPockets = lastStep,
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

  /**
   * Reconstructs a smooth circular density on the wheel from DFT harmonics k=1..3
   * (tilt dipole, oval quadrupole, diamond triad) clamped to positive simplex probabilities.
   */
  private fun computeFourierDistribution(
    n: Int,
    rawCounts: IntArray,
    totalSpins: Int,
    harmonics: List<FourierHarmonic>,
  ): DoubleArray {
    if (totalSpins < 8) {
      return DoubleArray(n) { 1.0 / n.toDouble() }
    }
    val damping = (totalSpins / (totalSpins + 24.0)).coerceIn(0.15, 0.85)
    val scores = DoubleArray(n) { 1.0 }
    for (idx in 0 until n) {
      val theta = (2.0 * PI * idx.toDouble()) / n.toDouble()
      var mod = 0.0
      for (h in harmonics) {
        if (h.order <= 3) {
          val phaseRad = Math.toRadians(h.phaseDeg * h.order)
          // Weight lower harmonics higher since physical tilt (k=1) & oval wear (k=2) dominate
          val orderWeight = when (h.order) {
            1 -> 1.0
            2 -> 0.55
            else -> 0.25
          }
          mod += h.amplitude * orderWeight * cos(h.order * theta - phaseRad)
        }
      }
      scores[idx] = exp((mod * damping * 1.4).coerceIn(-1.8, 1.8))
    }
    // Blend gently with raw pocket proportions for exact mechanical pocket defects
    val uniform = 1.0 / n.toDouble()
    val blended = DoubleArray(n) { idx ->
      val empirical = (rawCounts[idx] + 1.0) / (totalSpins + n.toDouble())
      0.70 * scores[idx] / scores.sum() + 0.30 * (empirical + uniform) * 0.5
    }
    return StatisticalMath.normalizeSimplex(blended)
  }

  private fun computeEwma(
    wheelType: WheelType,
    n: Int,
    spins: List<SpinObservation>,
    repeatHits: Int,
  ): DoubleArray {
    if (spins.isEmpty()) return DoubleArray(n) { 1.0 / n.toDouble() }
    val expectedRepeats = (spins.size - 1).coerceAtLeast(0) / n.toDouble()
    val hasExcessRepeatBias = repeatHits > expectedRepeats + 2.0 * sqrt(maxOf(1.0, expectedRepeats))
    val weights = DoubleArray(n) { 0.08 } // Smooth Laplace floor
    var decay = 1.0
    for (idx in spins.indices.reversed()) {
      val wheelIdx = WheelGeometry.pocketById(wheelType, spins[idx].pocketId).wheelIndex
      val isImmediateLast = idx == spins.lastIndex
      // Avoid spiking the exact last hit unless back-to-back repeats actually exceed chance (>2 sigma).
      val selfWeight = if (isImmediateLast && !hasExcessRepeatBias && spins.size >= 4) 0.10 else 0.55
      weights[wheelIdx] += decay * selfWeight
      for (offset in 1..2) {
        val k = if (offset == 1) 0.38 else 0.18
        weights[(wheelIdx - offset + n) % n] += decay * k
        weights[(wheelIdx + offset) % n] += decay * k
      }
      decay *= EWMA_DECAY
    }
    return StatisticalMath.normalizeSimplex(weights)
  }

  private data class MarkovSpeedBundle(
    val probs: DoubleArray,
    val bins: List<OffsetBin>,
    val stepCircular: CircularStats,
    val speedModel: SpeedOffsetModel,
    val lastStepPockets: Int?,
  )

  private fun computeMarkovAndSpeedModel(
    wheelType: WheelType,
    n: Int,
    spins: List<SpinObservation>,
    activeDirection: SpinDirection,
    liveKinematics: LiveKinematicsEstimate?,
  ): MarkovSpeedBundle {
    val offsetCounts = IntArray(n)
    val offsetScores = DoubleArray(n) { 0.12 } // Balanced Laplace prior so real circle steps emerge cleanly

    val stepAngles = mutableListOf<Double>()
    val stepWeights = mutableListOf<Double>()
    val rpmPairs = mutableListOf<Pair<Double, Double>>() // (wheelRpm, stepAngleRad)
    val recordedRpms = mutableListOf<Double>()
    val recordedBallLaps = mutableListOf<Double>()

    var lastStep: Int? = null
    for (s in spins) {
      s.wheelRpm?.takeIf { it > 0.0 }?.let { recordedRpms.add(it) }
      s.ballLapMs?.takeIf { it > 0.0 }?.let { recordedBallLaps.add(it) }
    }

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
      if (i == spins.lastIndex) {
        lastStep = offset
      }

      val directionMatchWeight = if (currSpin.direction == activeDirection) 1.0 else 0.40
      val stepAngle = (2.0 * PI * offset.toDouble()) / n.toDouble()
      stepAngles.add(stepAngle)
      stepWeights.add(directionMatchWeight)

      currSpin.wheelRpm?.takeIf { it > 0.0 }?.let { rpm ->
        rpmPairs.add(rpm to stepAngle)
      }

      // Apply recency-weighted circular Gaussian KDE around observed step offset
      val ageWeight = 0.55 + 0.45 * (i.toDouble() / spins.size.toDouble())
      for (d in 0 until n) {
        val dist = WheelGeometry.circularDistance(n, d, offset)
        if (dist <= 4) {
          offsetScores[d] +=
            directionMatchWeight * ageWeight * StatisticalMath.circularGaussianKernel(dist, MARKOV_SIGMA)
        }
      }
    }

    val stepCircular =
      StatisticalMath.circularStats(stepAngles.toDoubleArray(), stepWeights.toDoubleArray())

    // Speed-to-angle regression (linear-circular correlation: predicts step shift from wheel RPM)
    val avgRpm = if (recordedRpms.isNotEmpty()) recordedRpms.average() else 0.0
    val avgLap = if (recordedBallLaps.isNotEmpty()) recordedBallLaps.average() else 0.0
    var speedCorr = 0.0
    var speedPredictedOffset: Double? = null
    if (rpmPairs.size >= 4) {
      val targetRpm = liveKinematics?.wheelRpm ?: avgRpm
      val meanRpm = rpmPairs.map { it.first }.average()
      val varRpm = rpmPairs.sumOf { (it.first - meanRpm) * (it.first - meanRpm) }
      if (varRpm > 1e-4) {
        val meanC = rpmPairs.map { cos(it.second) }.average()
        val meanS = rpmPairs.map { sin(it.second) }.average()
        var covC = 0.0
        var covS = 0.0
        var varC = 0.0
        var varS = 0.0
        for ((r, ang) in rpmPairs) {
          val dr = r - meanRpm
          val dc = cos(ang) - meanC
          val ds = sin(ang) - meanS
          covC += dr * dc
          covS += dr * ds
          varC += dc * dc
          varS += ds * ds
        }
        val slopeC = covC / varRpm
        val slopeS = covS / varRpm
        val predC = meanC + slopeC * (targetRpm - meanRpm)
        val predS = meanS + slopeS * (targetRpm - meanRpm)
        val predAngle = (kotlin.math.atan2(predS, predC) + 2.0 * PI) % (2.0 * PI)
        speedPredictedOffset = (predAngle / (2.0 * PI)) * n.toDouble()
        val rC = if (varC > 1e-9) abs(covC) / sqrt(varRpm * varC) else 0.0
        val rS = if (varS > 1e-9) abs(covS) / sqrt(varRpm * varS) else 0.0
        speedCorr = maxOf(rC, rS).coerceIn(0.0, 1.0)
      }
    }

    val speedModel =
      SpeedOffsetModel(
        sampleCount = recordedRpms.size,
        avgWheelRpm = avgRpm,
        avgBallLapMs = avgLap,
        predictedOffsetPockets = speedPredictedOffset,
        offsetCorrelation = speedCorr,
      )

    // Blend speed-predicted offset into offset scores when RPM correlation is real
    if (speedPredictedOffset != null && speedCorr >= 0.35) {
      val spIdx = (speedPredictedOffset.roundToInt() % n + n) % n
      val boost = 0.6 * speedCorr * (rpmPairs.size / (rpmPairs.size + 8.0))
      for (d in 0 until n) {
        val dist = WheelGeometry.circularDistance(n, d, spIdx)
        if (dist <= 3) {
          offsetScores[d] += boost * StatisticalMath.circularGaussianKernel(dist, 1.4)
        }
      }
    }

    val offsetProbs = StatisticalMath.normalizeSimplex(offsetScores)
    val bins =
      (0 until n).map { d ->
        OffsetBin(offsetPockets = d, weight = offsetProbs[d], observedHits = offsetCounts[d])
      }

    if (spins.isEmpty()) {
      return MarkovSpeedBundle(
        probs = DoubleArray(n) { 1.0 / n.toDouble() },
        bins = bins,
        stepCircular = stepCircular,
        speedModel = speedModel,
        lastStepPockets = null,
      )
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
    return MarkovSpeedBundle(
      probs = StatisticalMath.normalizeSimplex(predicted),
      bins = bins,
      stepCircular = stepCircular,
      speedModel = speedModel,
      lastStepPockets = lastStep,
    )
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
      probs[i] = exp(-(circDist * circDist) / (2.0 * sigma * sigma))
    }
    return StatisticalMath.normalizeSimplex(probs)
  }

  private fun computeEnsembleWeights(
    totalSpins: Int,
    pValuePocket: Double,
    pValueSector: Double,
    rayleighP: Double,
    stepRayleighP: Double,
    liveKinematics: LiveKinematicsEstimate?,
  ): ModelWeights {
    val sampleMaturity = totalSpins / (totalSpins + 20.0)
    val spatialSignal = (1.0 - minOf(pValuePocket, pValueSector, rayleighP)).coerceIn(0.05, 0.98)
    val stepSignal = (1.0 - stepRayleighP).coerceIn(0.05, 0.98)
    val statStrength = (0.25 + 0.75 * sampleMaturity) * (0.35 + 0.65 * maxOf(spatialSignal, stepSignal))

    val uniformW = (1.0 - statStrength) * 0.30
    val bayesW = 0.28 * sampleMaturity + 0.26 * spatialSignal
    val fourierW = 0.22 * sampleMaturity + 0.24 * spatialSignal
    val ewmaW = 0.08 * sampleMaturity + 0.04
    val markovW = 0.28 * sampleMaturity + 0.56 * stepSignal

    return if (liveKinematics != null) {
      val liveW = (0.32 + 0.28 * liveKinematics.confidence).coerceIn(0.32, 0.60)
      val rem = 1.0 - liveW
      val sum = uniformW + bayesW + fourierW + ewmaW + markovW
      ModelWeights(
        uniform = rem * (uniformW / sum),
        bayesianSpatial = rem * (bayesW / sum),
        ewmaRecency = rem * (ewmaW / sum),
        markovSignature = rem * (markovW / sum),
        fourierHarmonic = rem * (fourierW / sum),
        liveKinematics = liveW,
      )
    } else {
      val sum = uniformW + bayesW + fourierW + ewmaW + markovW
      ModelWeights(
        uniform = uniformW / sum,
        bayesianSpatial = bayesW / sum,
        ewmaRecency = ewmaW / sum,
        markovSignature = markovW / sum,
        fourierHarmonic = fourierW / sum,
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
    val sampleComponent = (totalSpins / (totalSpins + 30.0)) * 30.0
    val pSignal = ((1.0 - minPValue).coerceIn(0.0, 1.0)) * 42.0
    val klComponent = (klDivergence * 160.0).coerceIn(0.0, 23.0)
    val liveBonus = (liveKinematics?.confidence ?: 0.0) * 28.0
    return (sampleComponent + pSignal + klComponent + liveBonus).coerceIn(5.0, 95.0)
  }

  private fun evaluateWalkForward(
    wheelType: WheelType,
    spins: List<SpinObservation>,
  ): Triple<Double, Double, Int> {
    val warmup = 10
    if (spins.size <= warmup) return Triple(0.0, 0.0, 0)
    var top1Hits = 0
    var top5Hits = 0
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
      val actualId = spins[t].pocketId
      if (snap.topPockets.firstOrNull()?.pocket?.pocketId == actualId) {
        top1Hits++
      }
      if (snap.topPockets.any { it.pocket.pocketId == actualId }) {
        top5Hits++
      }
      evaluated++
    }
    return if (evaluated > 0) {
      Triple(top1Hits.toDouble() / evaluated, top5Hits.toDouble() / evaluated, evaluated)
    } else {
      Triple(0.0, 0.0, 0)
    }
  }
}

object LiveKinematicsCalculator {
  private const val CRITICAL_DROP_RPM = 18.0

  fun estimate(
    wheelZeroTapTimesMs: List<Long>,
    ballLapTapTimesMs: List<Long>,
    pocketCount: Int,
    ballOppositeRotor: Boolean = true,
    nowMs: Long = System.currentTimeMillis(),
  ): LiveKinematicsEstimate? {
    if (wheelZeroTapTimesMs.size < 2 || ballLapTapTimesMs.size < 3) return null

    val wheelIntervals =
      wheelZeroTapTimesMs.takeLast(4).zipWithNext { a, b -> (b - a).toDouble() }.filter { it > 350.0 }
    if (wheelIntervals.isEmpty()) return null
    val avgWheelRevMs = wheelIntervals.average()
    val wheelRpm = 60_000.0 / avgWheelRevMs

    val ballIntervals =
      ballLapTapTimesMs.takeLast(5).zipWithNext { a, b -> (b - a).toDouble() }.filter { it in 220.0..4500.0 }
    if (ballIntervals.size < 2) return null

    val lapRpms = ballIntervals.map { 60_000.0 / it }
    val lapMidTimesSec =
      ballLapTapTimesMs.takeLast(ballIntervals.size + 1).zipWithNext { a, b -> ((a + b) * 0.5) / 1000.0 }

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

    val dropTimestampMs = nowMs + (remainingDropSec * 1000.0).toLong()
    val rotorElapsedSec = (dropTimestampMs - wheelZeroTapTimesMs.last()) / 1000.0
    val rotorRevFraction = (rotorElapsedSec * (wheelRpm / 60.0)) % 1.0

    val ballRevsToDrop = ((currentBallRpm + CRITICAL_DROP_RPM) * 0.5 / 60.0) * remainingDropSec
    val ballPhaseFraction = ballRevsToDrop % 1.0

    val relativeFraction =
      if (ballOppositeRotor) {
        (ballPhaseFraction - rotorRevFraction + 1.0) % 1.0
      } else {
        (ballPhaseFraction + rotorRevFraction) % 1.0
      }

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
