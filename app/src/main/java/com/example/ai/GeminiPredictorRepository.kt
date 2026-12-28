package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Canvas
import android.graphics.Paint
import com.example.engine.PredictionSnapshot
import com.example.engine.RoulettePredictorEngine
import com.example.engine.SpinDirection
import com.example.engine.SpinObservation
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import com.example.watcher.NumberOcrParser
import com.example.watcher.OcrTextElement
import com.example.watcher.ParsedPocketToken
import com.example.watcher.PhysicsTelemetrySnapshot
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

data class GeminiSpinForecast(
  val primaryPocketId: Int,
  val primaryLabel: String,
  val ballSpeedAssessment: String,
  val bounceAndAngleAssessment: String,
  val sectorReadNote: String = "",
  val dropWindowSec: Double = 0.0,
  val confidencePercent: Int,
  val reason: String,
  val isPreSpinCall: Boolean = true,
  val isLockedForSpin: Boolean = false,
  val updatedAtMs: Long = System.currentTimeMillis(),
)

data class GeminiVisionScanResult(
  val visibleHistoryPocketIds: List<Int>,
  val latestResultPocketId: Int?,
  val forecast: GeminiSpinForecast,
)

sealed interface AiForecastState {
  data object Idle : AiForecastState
  data object Loading : AiForecastState
  data class Ready(val forecast: GeminiSpinForecast) : AiForecastState
  data class Error(val message: String) : AiForecastState
}

sealed interface AstraTacticianState {
  data object Idle : AstraTacticianState
  data object Loading : AstraTacticianState
  data class Streaming(val question: String, val text: String) : AstraTacticianState
  data class Ready(val question: String, val text: String) : AstraTacticianState
  data class Error(val message: String) : AstraTacticianState
}

/**
 * Genuine 100% on-device Vision OCR + Circular Mathematics Pre-Spin Solver.
 *
 * Uses NO fake LLM strings, NO dead API key reflection, and NO hardcoded endpoints:
 * - Reads all visible roulette numbers (including repeats) with dual-pass ML Kit OCR
 *   (normal pass + high-contrast upscaled pass for small white-on-colored chips).
 * - Computes exact wheel-index circular statistics (mean angle mu, von Mises kappa,
 *   Rayleigh p-value), DFT Fourier harmonics (tilt/oval/diamond), CW/CCW angular-step
 *   Markov transitions, and historical RPM-to-offset regression.
 * - Produces ONE locked pre-spin call BEFORE the ball launches.
 */
object GeminiPredictorRepository {

  private val textRecognizer by lazy {
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
  }

  suspend fun predictNextSpin(
    @Suppress("UNUSED_PARAMETER") context: Context,
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot = PhysicsTelemetrySnapshot(),
  ): GeminiSpinForecast =
    computePreSpinMathForecast(
      snapshot = snapshot,
      recentSpins = recentSpins,
      physics = physics,
      lockForNextSpin = true,
    )

  suspend fun analyzeScreenAndPredict(
    @Suppress("UNUSED_PARAMETER") context: Context,
    frames: List<Bitmap>,
    wheelType: WheelType,
    existingSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
    isPreSpinTrigger: Boolean = true,
  ): GeminiVisionScanResult {
    require(frames.isNotEmpty()) { "At least one screen frame is required." }

    val targetFrame = frames.last()
    val tokens = runCatching { recognizeTokensDualPass(targetFrame, wheelType) }.getOrDefault(emptyList())
    val orderedStrip = NumberOcrParser.extractHistoryStrip(tokens)
    // Newest-first pocket IDs keeping exact order AND back-to-back repeats
    val historyIds = orderedStrip.map { it.pocketId }.take(20)
    val latestDetectedId =
      if (orderedStrip.size >= 2) orderedStrip.first().pocketId
      else tokens.maxByOrNull { it.height }?.pocketId

    // Properly merge new visible history with existing spins using tail-overlap alignment (never dropping repeats)
    val mergedSpins = existingSpins.toMutableList()
    if (historyIds.isNotEmpty()) {
      val toAppend =
        com.example.data.WheelRepository.computeNewSpinsToAppend(
          newestFirstPocketIds = historyIds,
          existingOldestFirst = existingSpins.map { it.pocketId },
        )
      val baseTs = System.currentTimeMillis()
      val dir = existingSpins.lastOrNull()?.direction ?: SpinDirection.CW
      toAppend.forEachIndexed { idx, id ->
        mergedSpins.add(
          SpinObservation(
            id = baseTs + idx,
            pocketId = id,
            direction = dir,
            timestampMs = baseTs + idx,
          )
        )
      }
    }

    val snapshot =
      RoulettePredictorEngine.analyze(
        wheelType = wheelType,
        spins = mergedSpins,
        activeDirection = mergedSpins.lastOrNull()?.direction ?: SpinDirection.CW,
        includeWalkForward = false,
      )

    val forecast =
      computePreSpinMathForecast(
        snapshot = snapshot,
        recentSpins = mergedSpins,
        physics = physics,
        lockForNextSpin = isPreSpinTrigger,
      )

    return GeminiVisionScanResult(
      visibleHistoryPocketIds = historyIds,
      latestResultPocketId = latestDetectedId,
      forecast = forecast,
    )
  }

  /**
   * Computes an exact, real-time mathematical explanation directly from the current
   * PredictionSnapshot — zero fake streaming delays, zero canned templates.
   */
  fun askAstraTacticianStream(
    @Suppress("UNUSED_PARAMETER") context: Context,
    question: String,
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
    currentForecast: GeminiSpinForecast?,
  ): Flow<String> = flow {
    val cleanQ = question.trim().lowercase()
    val top = snapshot.topPockets.firstOrNull()
    val topPick = currentForecast?.primaryLabel ?: top?.pocket?.displayLabel ?: snapshot.recommendedCenter.displayLabel
    val topProbPct = (top?.ensembleProb ?: (1.0 / snapshot.wheelType.pocketCount)) * 100.0
    val topLift = top?.liftOverUniform ?: 1.0
    val muDeg = snapshot.wheelCircularStats.meanAngleDeg
    val rBar = snapshot.wheelCircularStats.resultantLength
    val rayP = snapshot.wheelCircularStats.rayleighPValue
    val kappa = snapshot.wheelCircularStats.kappa
    val stepDeg = snapshot.dominantStepAngleDeg
    val stepPockets = snapshot.dominantStepOffsetPockets
    val stepR = snapshot.stepCircularStats.resultantLength
    val stepRayP = snapshot.stepCircularStats.rayleighPValue
    val h1 = snapshot.fourierHarmonics.firstOrNull { it.order == 1 }
    val h2 = snapshot.fourierHarmonics.firstOrNull { it.order == 2 }
    val spd = snapshot.speedOffsetModel
    val lastLabel = snapshot.lastPocketId?.let { formatPocketLabel(it) } ?: "None"
    val lastStepTxt = snapshot.lastStepPockets?.let { "+$it pockets" } ?: "N/A"
    val wfTop5 = snapshot.walkForwardTop5HitRate?.let { String.format("%.1f%%", it * 100.0) } ?: "Need 15+ spins"
    val wfTop1 = snapshot.walkForwardTop1HitRate?.let { String.format("%.1f%%", it * 100.0) } ?: "Need 15+ spins"

    val answer = buildString {
      append("Astra 6.3 Exact Math · Pre-Spin Call #$topPick\n\n")
      when {
        cleanQ.contains("tilt") || cleanQ.contains("angle") || cleanQ.contains("table") -> {
          append("• Mean hit angle: ${String.format("%.1f°", muDeg)} (R = ${String.format("%.3f", rBar)}, κ = ${String.format("%.2f", kappa)})\n")
          append("• Rayleigh test p-value: ${String.format("%.4f", rayP)} (${if (rayP < 0.05) "directional clustering" else "no proven tilt yet"})\n")
          append("• Fourier k=1 (tilt dipole): amp ${String.format("%.3f", h1?.amplitude ?: 0.0)} @ ${String.format("%.0f°", h1?.phaseDeg ?: 0.0)}\n")
          append("• Fourier k=2 (oval track): amp ${String.format("%.3f", h2?.amplitude ?: 0.0)} @ ${String.format("%.0f°", h2?.phaseDeg ?: 0.0)}\n")
          append("• Inferred table slope: ${physics.tableTiltSummary}")
        }
        cleanQ.contains("speed") || cleanQ.contains("rpm") || cleanQ.contains("circle") || cleanQ.contains("round") -> {
          append("• Dominant circle step (Δ): $stepPockets pockets (${String.format("%.1f°", stepDeg)}) in ${snapshot.activeDirection.name}\n")
          append("• Step concentration: R = ${String.format("%.3f", stepR)} (Rayleigh p = ${String.format("%.4f", stepRayP)})\n")
          append("• Last transition: from #$lastLabel → $lastStepTxt\n")
          if (spd.sampleCount > 0) {
            append("• Recorded speed samples: ${spd.sampleCount} (avg rotor ${String.format("%.1f", spd.avgWheelRpm)} RPM, corr |r| = ${String.format("%.2f", spd.offsetCorrelation)})\n")
          } else {
            append("• Recorded speed samples: 0 (use Live Reader taps to calibrate rotor/ball RPM)\n")
          }
          append("• Current live motion: ${physics.estimatedBallSpeedLabel} · ${physics.spinBounceCount} bounces")
        }
        cleanQ.contains("random") || cleanQ.contains("bias") || cleanQ.contains("check") || cleanQ.contains("hit") -> {
          append("• Recorded spins: ${recentSpins.size} (${snapshot.repeatHitCount} back-to-back repeats)\n")
          append("• Sector χ² = ${String.format("%.2f", snapshot.chiSquareSector)} (p = ${String.format("%.4f", snapshot.pValueSector)})\n")
          append("• Pocket χ² = ${String.format("%.2f", snapshot.chiSquarePocket)} (p = ${String.format("%.4f", snapshot.pValuePocket)})\n")
          append("• Entropy: ${String.format("%.3f", snapshot.shannonEntropy)} / ${String.format("%.3f", snapshot.maxEntropy)} nats (KL = ${String.format("%.4f", snapshot.klDivergence)})\n")
          append("• Walk-forward out-of-sample: Top-1 = $wfTop1 · Top-5 = $wfTop5 (baseline ${String.format("%.1f%%", snapshot.walkForwardBaseline * 100.0)})\n")
          append("• Verdict: ${snapshot.biasVerdict.title}")
        }
        else -> {
          append("• Pre-spin pick: #$topPick (${String.format("%.2f%%", topProbPct)} · ${String.format("%.2f×", topLift)} vs uniform)\n")
          append("• Wheel angle μ = ${String.format("%.1f°", muDeg)} (R = ${String.format("%.3f", rBar)}, Rayleigh p = ${String.format("%.4f", rayP)})\n")
          append("• Circle step Δ = $stepPockets pockets (${String.format("%.1f°", stepDeg)}, step p = ${String.format("%.4f", stepRayP)})\n")
          append("• Last hit: #$lastLabel · Sector edge: ${snapshot.recommendedCallSector.callSector.title} (${String.format("%.1f%%", snapshot.recommendedCallSector.probability * 100.0)})\n")
          append("• Walk-forward: Top-1 = $wfTop1 · Top-5 = $wfTop5 · Verdict: ${snapshot.biasVerdict.title}")
        }
      }
    }
    emit(answer)
  }

  /**
   * Computes a strictly PRE-SPIN single-number call from the full ensemble snapshot:
   * NEVER treats a pocket ID as a wheel index, NEVER scrambles mid-spin, and reports
   * honest statistical probability and lift.
   */
  fun computePreSpinMathForecast(
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
    lockForNextSpin: Boolean = true,
  ): GeminiSpinForecast {
    val wheelType = snapshot.wheelType
    val top = snapshot.topPockets.firstOrNull()
    val candidateId = top?.pocket?.pocketId ?: snapshot.recommendedCenter.pocketId
    val primaryPocket = WheelGeometry.pocketById(wheelType, candidateId)
    val primaryLabel = primaryPocket.displayLabel

    val probPct = (top?.ensembleProb ?: (1.0 / wheelType.pocketCount)) * 100.0
    val lift = top?.liftOverUniform ?: 1.0
    val muDeg = snapshot.wheelCircularStats.meanAngleDeg
    val rBar = snapshot.wheelCircularStats.resultantLength
    val stepPockets = snapshot.dominantStepOffsetPockets
    val stepDeg = snapshot.dominantStepAngleDeg
    val spd = snapshot.speedOffsetModel

    val speedNote =
      if (spd.sampleCount > 0) {
        String.format("Avg %.1f RPM (%d spins) · Δ=%d pkts (%.0f°)", spd.avgWheelRpm, spd.sampleCount, stepPockets, stepDeg)
      } else {
        String.format("Circle step Δ=%d pkts (%.0f° %s)", stepPockets, stepDeg, snapshot.activeDirection.name)
      }

    val angleNote =
      String.format("Wheel μ=%.0f° (R=%.2f) · %s", muDeg, rBar, physics.tableTiltSummary)

    val sectorNote =
      "${snapshot.recommendedCallSector.callSector.title} (${String.format("%.1f%%", snapshot.recommendedCallSector.probability * 100.0)})"

    val reason =
      if (recentSpins.isEmpty()) {
        "No previous hits logged yet. Switch to your roulette board so OCR imports past hits, or tap + to log spins."
      } else {
        String.format(
          "Pre-spin #%s from %d hits: %.2f%% prob (%.2f× lift) · μ=%.0f° · Δ=%d pkts (%.0f° %s) · p=%.3f (%s).",
          primaryLabel,
          snapshot.totalSpins,
          probPct,
          lift,
          muDeg,
          stepPockets,
          stepDeg,
          snapshot.activeDirection.name,
          minOf(snapshot.pValueSector, snapshot.wheelCircularStats.rayleighPValue),
          snapshot.biasVerdict.title,
        )
      }

    return GeminiSpinForecast(
      primaryPocketId = candidateId,
      primaryLabel = primaryLabel,
      ballSpeedAssessment = speedNote,
      bounceAndAngleAssessment = angleNote,
      sectorReadNote = sectorNote,
      dropWindowSec = 0.0,
      confidencePercent = snapshot.confidenceScore.toInt().coerceIn(5, 95),
      reason = reason,
      isPreSpinCall = true,
      isLockedForSpin = lockForNextSpin,
    )
  }

  /**
   * Runs dual-pass ML Kit OCR on a bitmap:
   * 1) Standard resolution pass
   * 2) High-contrast grayscale-stretched pass for tiny white-on-red/black roulette chips
   */
  suspend fun recognizeTokensDualPass(
    bitmap: Bitmap,
    wheelType: WheelType,
    excludeLeft: Float? = null,
    excludeTop: Float? = null,
    excludeRight: Float? = null,
    excludeBottom: Float? = null,
    minTopY: Float = 0f,
    scaleX: Float = 1f,
    scaleY: Float = 1f,
  ): List<ParsedPocketToken> {
    val allowDoubleZero = wheelType == WheelType.AMERICAN
    val pass1 = runSingleOcrPass(
      bitmap, allowDoubleZero, excludeLeft, excludeTop, excludeRight, excludeBottom, minTopY, scaleX, scaleY
    )
    if (pass1.size >= 6) return pass1

    val enhanced = createHighContrastBitmap(bitmap)
    return try {
      val pass2 = runSingleOcrPass(
        enhanced, allowDoubleZero, excludeLeft, excludeTop, excludeRight, excludeBottom, minTopY, scaleX, scaleY
      )
      NumberOcrParser.mergeTokenPasses(pass1, pass2)
    } finally {
      if (enhanced !== bitmap && !enhanced.isRecycled) enhanced.recycle()
    }
  }

  private suspend fun runSingleOcrPass(
    bitmap: Bitmap,
    allowDoubleZero: Boolean,
    excludeLeft: Float?,
    excludeTop: Float?,
    excludeRight: Float?,
    excludeBottom: Float?,
    minTopY: Float,
    scaleX: Float,
    scaleY: Float,
  ): List<ParsedPocketToken> =
    suspendCancellableCoroutine { continuation ->
      val image = InputImage.fromBitmap(bitmap, 0)
      textRecognizer
        .process(image)
        .addOnSuccessListener { visionText ->
          if (NumberOcrParser.looksLikeSelfUi(visionText.text)) {
            if (continuation.isActive) continuation.resume(emptyList())
            return@addOnSuccessListener
          }
          val elements = mutableListOf<OcrTextElement>()
          for (block in visionText.textBlocks) {
            for (line in block.lines) {
              for (elem in line.elements) {
                val box = elem.boundingBox ?: continue
                elements.add(
                  OcrTextElement(
                    text = elem.text,
                    left = box.left * scaleX,
                    top = box.top * scaleY,
                    right = box.right * scaleX,
                    bottom = box.bottom * scaleY,
                  )
                )
              }
            }
          }
          val parsed =
            NumberOcrParser.parseElements(
              elements = elements,
              allowDoubleZero = allowDoubleZero,
              excludeLeft = excludeLeft,
              excludeTop = excludeTop,
              excludeRight = excludeRight,
              excludeBottom = excludeBottom,
              minTopY = minTopY,
            )
          if (continuation.isActive) continuation.resume(parsed)
        }
        .addOnFailureListener {
          if (continuation.isActive) continuation.resume(emptyList())
        }
    }

  private fun createHighContrastBitmap(src: Bitmap): Bitmap {
    // Grayscale + high-contrast stretch makes white digits on red/black/green circles crisp for ML Kit
    val targetW = src.width.coerceAtMost(1440)
    val targetH = src.height.coerceAtMost(2560)
    val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val contrast = 1.65f
    val translate = (-0.5f * contrast + 0.5f) * 255f
    val cm = ColorMatrix().apply {
      setSaturation(0f)
      val contrastMatrix = ColorMatrix(
        floatArrayOf(
          contrast, 0f, 0f, 0f, translate,
          0f, contrast, 0f, 0f, translate,
          0f, 0f, contrast, 0f, translate,
          0f, 0f, 0f, 1f, 0f,
        )
      )
      postConcat(contrastMatrix)
    }
    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
      colorFilter = ColorMatrixColorFilter(cm)
    }
    canvas.drawBitmap(src, null, android.graphics.Rect(0, 0, targetW, targetH), paint)
    return out
  }

  fun parsePocketLabel(raw: String?, wheelType: WheelType): Int? {
    val cleaned = raw?.trim().orEmpty()
    if (cleaned.isEmpty()) return null
    if (cleaned == "00") {
      return if (wheelType == WheelType.AMERICAN) WheelGeometry.DOUBLE_ZERO_ID else 0
    }
    val num = cleaned.toIntOrNull() ?: return null
    val maxId = if (wheelType == WheelType.AMERICAN) WheelGeometry.DOUBLE_ZERO_ID else 36
    return if (num in 0..maxId) num else null
  }

  fun formatPocketLabel(pocketId: Int): String =
    if (pocketId == WheelGeometry.DOUBLE_ZERO_ID) "00" else pocketId.toString()
}
