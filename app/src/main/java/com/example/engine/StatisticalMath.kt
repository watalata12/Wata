package com.example.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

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

  fun normalizeSimplex(values: DoubleArray): DoubleArray {
    val sum = values.sum()
    if (sum <= 1e-15) {
      val uniform = 1.0 / values.size.toDouble()
      return DoubleArray(values.size) { uniform }
    }
    return DoubleArray(values.size) { values[it] / sum }
  }
}
