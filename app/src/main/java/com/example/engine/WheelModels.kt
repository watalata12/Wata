package com.example.engine

enum class WheelType(val pocketCount: Int, val label: String, val shortLabel: String) {
  EUROPEAN(37, "European (Single 0)", "EU · 37"),
  AMERICAN(38, "American (0 & 00)", "US · 38"),
}

enum class PocketColor {
  GREEN,
  RED,
  BLACK,
}

enum class SpinDirection(val label: String) {
  CW("Clockwise"),
  CCW("Counter-CW"),
}

enum class CallSector(val title: String, val subtitle: String) {
  VOISINS("Voisins du Zéro", "17 numbers around zero"),
  TIERS("Tiers du Cylindre", "12 numbers opposite zero"),
  ORPHELINS("Orphelins", "8 numbers in wheel slices"),
  JEU_ZERO("Jeu Zéro", "7 numbers nearest zero"),
}

enum class BiasVerdict(val title: String, val description: String) {
  INSUFFICIENT_DATA(
    "Collecting Baseline",
    "Log at least 12 spins to evaluate Chi-Square wheel bias.",
  ),
  UNIFORM(
    "Uniform Wheel",
    "Distribution matches a balanced wheel (p ≥ 0.20).",
  ),
  WATCH_DRIFT(
    "Emerging Drift",
    "Slight sector skew detected (0.05 ≤ p < 0.20). Keep logging.",
  ),
  SIGNIFICANT_BIAS(
    "Significant Bias",
    "Statistically significant non-uniformity (p < 0.05).",
  ),
}

data class PocketInfo(
  val pocketId: Int,
  val displayLabel: String,
  val wheelIndex: Int,
  val color: PocketColor,
  val angleDeg: Float,
)

data class SpinObservation(
  val id: Long = 0L,
  val pocketId: Int,
  val direction: SpinDirection = SpinDirection.CW,
  val wheelRpm: Double? = null,
  val ballLapMs: Double? = null,
  val timestampMs: Long = System.currentTimeMillis(),
)

data class LiveKinematicsEstimate(
  val wheelRpm: Double,
  val ballRpm: Double,
  val ballDecelRpmPerSec: Double,
  val estimatedDropSec: Double,
  val predictedWheelIndex: Double,
  val scatterSigmaPockets: Double,
  val confidence: Double,
)

object WheelGeometry {
  const val DOUBLE_ZERO_ID = 37

  private val EUROPEAN_SEQUENCE =
    listOf(
      0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10,
      5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26,
    )

  private val AMERICAN_SEQUENCE =
    listOf(
      0, 28, 9, 26, 30, 11, 7, 20, 32, 17, 5, 22, 34, 15, 3, 24, 36, 13, 1,
      DOUBLE_ZERO_ID, 27, 10, 25, 29, 12, 8, 19, 31, 18, 6, 21, 33, 16, 4, 23,
      14, 35, 2,
    )

  private val RED_NUMBERS =
    setOf(1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36)

  private val VOISINS_SET =
    setOf(22, 18, 29, 7, 28, 12, 35, 3, 26, 0, 32, 15, 19, 4, 21, 2, 25)
  private val TIERS_SET = setOf(27, 13, 36, 11, 30, 8, 23, 10, 5, 24, 16, 33)
  private val ORPHELINS_SET = setOf(1, 20, 14, 31, 9, 17, 34, 6)
  private val JEU_ZERO_SET = setOf(12, 35, 3, 26, 0, 32, 15)

  private val europeanPockets: List<PocketInfo> = buildPockets(EUROPEAN_SEQUENCE)
  private val americanPockets: List<PocketInfo> = buildPockets(AMERICAN_SEQUENCE)

  private val europeanById: Map<Int, PocketInfo> = europeanPockets.associateBy { it.pocketId }
  private val americanById: Map<Int, PocketInfo> = americanPockets.associateBy { it.pocketId }

  private fun buildPockets(sequence: List<Int>): List<PocketInfo> {
    val step = 360f / sequence.size.toFloat()
    return sequence.mapIndexed { idx, id ->
      PocketInfo(
        pocketId = id,
        displayLabel = if (id == DOUBLE_ZERO_ID) "00" else id.toString(),
        wheelIndex = idx,
        color = colorForId(id),
        angleDeg = idx * step,
      )
    }
  }

  fun colorForId(pocketId: Int): PocketColor =
    when {
      pocketId == 0 || pocketId == DOUBLE_ZERO_ID -> PocketColor.GREEN
      pocketId in RED_NUMBERS -> PocketColor.RED
      else -> PocketColor.BLACK
    }

  fun pockets(wheelType: WheelType): List<PocketInfo> =
    when (wheelType) {
      WheelType.EUROPEAN -> europeanPockets
      WheelType.AMERICAN -> americanPockets
    }

  fun pocketById(wheelType: WheelType, pocketId: Int): PocketInfo {
    val map = if (wheelType == WheelType.EUROPEAN) europeanById else americanById
    return map[pocketId] ?: pockets(wheelType).first()
  }

  fun pocketAtIndex(wheelType: WheelType, wheelIndex: Int): PocketInfo {
    val list = pockets(wheelType)
    val n = list.size
    val wrapped = ((wheelIndex % n) + n) % n
    return list[wrapped]
  }

  fun circularDistance(count: Int, indexA: Int, indexB: Int): Int {
    val raw = kotlin.math.abs(indexA - indexB)
    return minOf(raw, count - raw)
  }

  fun neighbors(wheelType: WheelType, centerPocketId: Int, radius: Int = 2): List<PocketInfo> {
    val list = pockets(wheelType)
    val n = list.size
    val center = pocketById(wheelType, centerPocketId).wheelIndex
    return (-radius..radius).map { offset ->
      val idx = ((center + offset) % n + n) % n
      list[idx]
    }
  }

  fun sectorIndex(wheelType: WheelType, wheelIndex: Int, sectorCount: Int = 6): Int {
    val n = wheelType.pocketCount
    return (wheelIndex * sectorCount / n).coerceIn(0, sectorCount - 1)
  }

  fun pocketsInCallSector(callSector: CallSector): Set<Int> =
    when (callSector) {
      CallSector.VOISINS -> VOISINS_SET
      CallSector.TIERS -> TIERS_SET
      CallSector.ORPHELINS -> ORPHELINS_SET
      CallSector.JEU_ZERO -> JEU_ZERO_SET
    }

  fun callSectorForPocket(pocketId: Int): CallSector =
    when (pocketId) {
      in JEU_ZERO_SET -> CallSector.JEU_ZERO
      in VOISINS_SET -> CallSector.VOISINS
      in TIERS_SET -> CallSector.TIERS
      else -> CallSector.ORPHELINS
    }
}
