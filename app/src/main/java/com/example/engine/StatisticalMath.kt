package com.example.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

data class CircularStats(
  val meanAngleRad: Double,
  val meanAngleDeg: Double,
  val resultantLength: Double,
  val kappa: Double,
  val rayleighZ: Double,
  val rayleighPValue: Double,
)

data class FourierHarmonic(
  val order: Int,
  val amplitude: Double,
  val phaseDeg: Double,
  val powerShare: Double,
)

object StatisticalMath {
  private val LANCZOS_COEFFS =
    doubleArrayOf(
      76.18009172947146,
      -86.50532032941677,
      24.01409824083091,
      -1.231739572450155,
      0.1208650973866179e-2,
      -0.5395239384953e-5,
    )

  fun logGamma(z: Double): Double {
    var x = z
    var y = z
    var tmp = x + 5.5
    tmp -= (x + 0.5) * ln(tmp)
    var ser = 1.000000000190015
    for (c in LANCZOS_COEFFS) {
      y += 1.0
      ser += c / y
    }
    return -tmp + ln(2.5066282746310005 * ser / x)
  }

  /**
   * Regularized upper incomplete gamma Q(a, x) = 1 - P(a, x),
   * giving exact right-tail p-value for Chi-Square(df) via Q(df/2, chiSq/2).
   */
  fun regularizedUpperGammaQ(a: Double, x: Double): Double {
    if (x <= 0.0) return 1.0
    if (a <= 0.0) return 0.0
    return if (x < a + 1.0) {
      1.0 - gammaSeriesP(a, x)
    } else {
      gammaContinuedFractionQ(a, x)
    }
  }

  private fun gammaSeriesP(a: Double, x: Double): Double {
    val gln = logGamma(a)
    var ap = a
    var sum = 1.0 / a
    var del = sum
    for (n in 1..200) {
      ap += 1.0
      del *= x / ap
      sum += del
      if (abs(del) < abs(sum) * 1e-12) break
    }
    return (sum * exp(-x + a * ln(x) - gln)).coerceIn(0.0, 1.0)
  }

  private fun gammaContinuedFractionQ(a: Double, x: Double): Double {
    val gln = logGamma(a)
    val fpMin = 1e-30
    var b = x + 1.0 - a
    var c = 1.0 / fpMin
    var d = 1.0 / b
    var h = d
    for (i in 1..200) {
      val an = -i * (i - a)
      b += 2.0
      d = an * d + b
      if (abs(d) < fpMin) d = fpMin
      c = b + an / c
      if (abs(c) < fpMin) c = fpMin
      d = 1.0 / d
      val del = d * c
      h *= del
      if (abs(del - 1.0) < 1e-12) break
    }
    return (exp(-x + a * ln(x) - gln) * h).coerceIn(0.0, 1.0)
  }

  fun chiSquarePValue(chiSq: Double, df: Int): Double {
    if (df <= 0 || chiSq <= 0.0) return 1.0
    return regularizedUpperGammaQ(df / 2.0, chiSq / 2.0)
  }

  /**
   * Exact circular statistics on angles in radians:
   * - mean angle mu in [0, 2*pi)
   * - mean resultant length R in [0, 1]
   * - MLE von Mises concentration kappa (Best & Fisher 1981 piecewise approximation)
   * - Rayleigh test Z = n * R^2 and small-sample-corrected p-value
   */
  fun circularStats(anglesRad: DoubleArray, weights: DoubleArray? = null): CircularStats {
    val n = anglesRad.size
    if (n == 0) {
      return CircularStats(0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
    }
    var sumW = 0.0
    var sumCos = 0.0
    var sumSin = 0.0
    for (i in 0 until n) {
      val w = weights?.getOrNull(i) ?: 1.0
      if (w <= 0.0) continue
      sumW += w
      sumCos += w * cos(anglesRad[i])
      sumSin += w * sin(anglesRad[i])
    }
    if (sumW <= 1e-12) {
      return CircularStats(0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
    }
    val cBar = sumCos / sumW
    val sBar = sumSin / sumW
    val rBar = sqrt(cBar * cBar + sBar * sBar).coerceIn(0.0, 1.0)
    val muRad = (atan2(sBar, cBar) + 2.0 * PI) % (2.0 * PI)
    val muDeg = Math.toDegrees(muRad)
    val kappa = estimateVonMisesKappa(rBar)

    val effectiveN = sumW
    val z = effectiveN * rBar * rBar
    // Small-sample corrected Rayleigh p-value (Zar / Mardia & Jupp)
    val pRaw =
      if (effectiveN >= 2.0) {
        exp(sqrt(1.0 + 4.0 * effectiveN + 4.0 * (effectiveN * effectiveN - z * effectiveN)) - (1.0 + 2.0 * effectiveN))
      } else {
        1.0
      }
    val pVal = if (pRaw.isNaN()) exp(-z).coerceIn(0.0, 1.0) else pRaw.coerceIn(0.0, 1.0)
    return CircularStats(
      meanAngleRad = muRad,
      meanAngleDeg = muDeg,
      resultantLength = rBar,
      kappa = kappa,
      rayleighZ = z,
      rayleighPValue = pVal,
    )
  }

  /**
   * Best & Fisher (1981) MLE approximation for von Mises concentration kappa given R-bar.
   */
  fun estimateVonMisesKappa(rBar: Double): Double {
    val r = rBar.coerceIn(0.0, 0.995)
    return when {
      r < 0.53 -> 2.0 * r + r * r * r + (5.0 * r * r * r * r * r) / 6.0
      r < 0.85 -> -0.4 + 1.39 * r + 0.43 / (1.0 - r)
      else -> 1.0 / (r * r * r - 4.0 * r * r + 3.0 * r).coerceAtLeast(1e-4)
    }.coerceIn(0.0, 20.0)
  }

  /**
   * Discrete Fourier Transform harmonics (k = 1..maxOrder) on circular pocket counts:
   * - k=1: single-side wheel tilt / gravity drop funnel (dipole)
   * - k=2: oval / warped wheel track or twin opposite zones (quadrupole)
   * - k=3,4: deflector/diamond bounce symmetry
   */
  fun computeFourierHarmonics(counts: IntArray, maxOrder: Int = 4): List<FourierHarmonic> {
    val n = counts.size
    val total = counts.sum().toDouble()
    if (n == 0 || total <= 0.0) {
      return (1..maxOrder).map { FourierHarmonic(it, 0.0, 0.0, 0.0) }
    }
    var totalPower = 0.0
    val raw = mutableListOf<Triple<Int, Double, Double>>()
    for (k in 1..maxOrder) {
      var re = 0.0
      var im = 0.0
      for (idx in 0 until n) {
        val angle = (2.0 * PI * k * idx) / n.toDouble()
        re += counts[idx] * cos(angle)
        im += counts[idx] * sin(angle)
      }
      val amp = (2.0 * sqrt(re * re + im * im)) / total
      val phaseDeg = ((Math.toDegrees(atan2(im, re)) / k.toDouble()) + 360.0) % 360.0
      val power = amp * amp
      totalPower += power
      raw.add(Triple(k, amp, phaseDeg))
    }
    return raw.map { (k, amp, phaseDeg) ->
      FourierHarmonic(
        order = k,
        amplitude = amp,
        phaseDeg = phaseDeg,
        powerShare = if (totalPower > 1e-12) (amp * amp) / totalPower else 0.0,
      )
    }
  }

  fun shannonEntropy(probs: DoubleArray): Double {
    var h = 0.0
    for (p in probs) {
      if (p > 1e-15) {
        h -= p * ln(p)
      }
    }
    return h
  }

  fun klDivergenceFromUniform(probs: DoubleArray): Double {
    val n = probs.size
    if (n == 0) return 0.0
    val u = 1.0 / n.toDouble()
    var kl = 0.0
    for (p in probs) {
      if (p > 1e-15) {
        kl += p * ln(p / u)
      }
    }
    return maxOf(0.0, kl)
  }

  fun circularGaussianKernel(dist: Int, sigma: Double): Double {
    if (sigma <= 0.0) return if (dist == 0) 1.0 else 0.0
    val d = dist.toDouble()
    return exp(-(d * d) / (2.0 * sigma * sigma)) / (sqrt(2.0 * PI) * sigma)
  }

  fun vonMisesKernel(angleDiffRad: Double, kappa: Double): Double =
    exp(kappa * cos(angleDiffRad))

  fun normalizeSimplex(values: DoubleArray): DoubleArray {
    val sum = values.sum()
    if (sum <= 1e-15) {
      val uniform = 1.0 / values.size.toDouble()
      return DoubleArray(values.size) { uniform }
    }
    return DoubleArray(values.size) { values[it] / sum }
  }
}
