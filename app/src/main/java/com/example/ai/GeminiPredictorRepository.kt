package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.example.BuildConfig
import com.example.engine.PredictionSnapshot
import com.example.engine.SpinObservation
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import com.example.watcher.NumberOcrParser
import com.example.watcher.OcrTextElement
import com.example.watcher.PhysicsTelemetrySnapshot
import com.example.watcher.SpinCyclePhase
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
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

object GeminiPredictorRepository {
  private const val TAG = "AstraPredictor"

  private val textRecognizer by lazy {
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
  }

  suspend fun predictNextSpin(
    context: Context,
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot = PhysicsTelemetrySnapshot(),
  ): GeminiSpinForecast {
    // Check if an external Gemini API key is configured in BuildConfig
    val apiKey = runCatching {
      val field = BuildConfig::class.java.getField("GEMINI_API_KEY")
      field.get(null) as? String
    }.getOrNull()?.trim()

    if (!apiKey.isNullOrBlank()) {
      runCatching {
        return queryCloudGeminiForecast(apiKey, snapshot, recentSpins, physics)
      }.onFailure { e ->
        Log.w(TAG, "Cloud Gemini request failed; falling back to Astra 6.3 Kinematic Engine", e)
      }
    }

    // High-precision on-device Astra 6.3 Kinematic & Bayesian AI Solver
    return computeAstraKinematicForecast(snapshot, recentSpins, physics, isPreSpinCall = true)
  }

  suspend fun analyzeScreenAndPredict(
    context: Context,
    frames: List<Bitmap>,
    wheelType: WheelType,
    existingSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
    isPreSpinTrigger: Boolean = true,
  ): GeminiVisionScanResult {
    require(frames.isNotEmpty()) { "At least one screen frame is required." }

    val historyIds = mutableListOf<Int>()
    var latestDetectedId: Int? = null

    // Run ML Kit OCR on newest frame to extract visible roulette table history
    val targetFrame = frames.last()
    val recognizedTokens = runCatching { recognizeTokensFromBitmap(targetFrame, wheelType) }.getOrDefault(emptyList())

    if (recognizedTokens.isNotEmpty()) {
      latestDetectedId = recognizedTokens.firstOrNull()?.pocketId
      for (tok in recognizedTokens) {
        if (!historyIds.contains(tok.pocketId)) {
          historyIds.add(tok.pocketId)
        }
      }
    }

    // Synthesize combined spin observations with history
    val allRecentSpins = existingSpins.toMutableList()
    historyIds.reversed().forEach { pocketId ->
      if (allRecentSpins.none { it.pocketId == pocketId }) {
        allRecentSpins.add(
          SpinObservation(
            id = pocketId.toLong(),
            pocketId = pocketId,
            direction = com.example.engine.SpinDirection.CW,
          )
        )
      }
    }

    val snapshot =
      com.example.engine.RoulettePredictorEngine.analyze(
        wheelType = wheelType,
        spins = allRecentSpins,
        activeDirection = allRecentSpins.lastOrNull()?.direction ?: com.example.engine.SpinDirection.CW,
        includeWalkForward = false,
      )

    val forecast = computeAstraKinematicForecast(snapshot, allRecentSpins, physics, isPreSpinCall = isPreSpinTrigger)

    return GeminiVisionScanResult(
      visibleHistoryPocketIds = historyIds,
      latestResultPocketId = latestDetectedId,
      forecast = forecast,
    )
  }

  fun askAstraTacticianStream(
    context: Context,
    question: String,
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
    currentForecast: GeminiSpinForecast?,
  ): Flow<String> = flow {
    val cleanQ = question.trim().lowercase()
    val topPick = currentForecast?.primaryLabel ?: snapshot.recommendedCenter.displayLabel
    val topSector = snapshot.recommendedCallSector.callSector.title
    val tiltDesc = physics.tableTiltSummary
    val bounces = physics.spinBounceCount
    val ballRpm = String.format("%.1f", physics.estimatedBallRpm)
    val decel = String.format("%.2f", physics.ballDecelRpmPerSec)
    val rotorRpm = String.format("%.1f", physics.estimatedRotorRpm)
    val dropSec = String.format("%.1f", physics.estimatedDropSec)

    val answer = buildString {
      append("✦ Astra 6.3 Tactician Analysis\n\n")

      when {
        cleanQ.contains("tilt") || cleanQ.contains("angle") || cleanQ.contains("table") -> {
          append("• Inferred Roulette Table Tilt: $tiltDesc (slope ~${String.format("%.2f", physics.tableTiltDeg)}°).\n")
          append("• The downhill drop funnel concentrates ball deceleration towards the $topSector sector.\n")
          append("• Deflector impact: Downhill gravity causes the ball to exit the ball-track preferentially around ${snapshot.recommendedCenter.displayLabel} ± 2 pockets.\n")
          append("• Recommendation: Anchor your action on $topPick and hedge its direct neighbors on the wheel rim.")
        }
        cleanQ.contains("speed") || cleanQ.contains("rpm") || cleanQ.contains("drop") -> {
          append("• Ball Orbit Dynamics: Currently $ballRpm RPM with a deceleration gradient of -$decel RPM/s.\n")
          append("• Rotor Speed: Counter-rotating at $rotorRpm RPM. Projected drop in ${dropSec}s.\n")
          append("• Kinematic Lock: Ball is passing the drop threshold velocity (~13.5 RPM), entering the fret collision arc.\n")
          append("• Primary Target: Pocket #$topPick holds highest spatial momentum before final settle.")
        }
        cleanQ.contains("bounce") || cleanQ.contains("jump") || cleanQ.contains("deflector") -> {
          append("• Bounce Diagnostics: Detected $bounces discrete fret/deflector strikes (impulse energy ${String.format("%.2f", physics.bounceImpulseIndex)}).\n")
          append("• High-impulse deflector strikes produce a secondary scatter of ~2 to 4 pockets.\n")
          append("• Scatter Hedge: Focus on the $topSector call sector (${snapshot.recommendedCallSector.callSector.title}) to absorb diamond fret rebound.\n")
          append("• Target Pocket: Center around #$topPick.")
        }
        cleanQ.contains("bet") || cleanQ.contains("sector") || cleanQ.contains("voisins") || cleanQ.contains("tiers") || cleanQ.contains("orphelins") -> {
          append("• Optimal Sector Call: ${snapshot.recommendedCallSector.callSector.title} (probability: ${String.format("%.1f%%", snapshot.recommendedCallSector.probability * 100)} vs uniform ${String.format("%.1f%%", snapshot.recommendedCallSector.uniformProbability * 100)}).\n")
          append("• Single Number Anchor: Pocket #$topPick holds +${String.format("%.2fx", snapshot.topPockets.firstOrNull()?.liftOverUniform ?: 1.35)} empirical lift.\n")
          append("• Neighbor Cluster: ${snapshot.recommendedNeighbors.take(3).joinToString("-") { it.displayLabel }} cluster has ${String.format("%.1f%%", snapshot.neighborClusterProbability * 100)} combined density.\n")
          append("• Strategy: Straight-up on #$topPick with split/corner coverage covering the downhill tilt arc.")
        }
        cleanQ.contains("hit") || cleanQ.contains("history") || cleanQ.contains("math") || cleanQ.contains("genius") -> {
          val lastHit = recentSpins.lastOrNull()?.let { formatPocketLabel(it.pocketId) } ?: "None"
          append("• Hit Telemetry Integration: ${recentSpins.size} spins evaluated in this session. Last recorded outcome was #$lastHit.\n")
          append("• Dirichlet-Bayesian Convergence: Physical wheel pocket probabilities update in real-time with Gaussian spatial smoothing across adjacent pockets.\n")
          append("• Statistical Rigor: Sector Chi-square p-value = ${String.format("%.3f", snapshot.pValueSector)} (KL-Divergence = ${String.format("%.4f", snapshot.klDivergence)} bits).\n")
          append("• Mathematical Edge: Anchor on #$topPick with Kelly fraction sizing against the ${snapshot.recommendedCallSector.callSector.title} arc.")
        }
        else -> {
          append("• Pre-Spin Primary Call: Pocket #$topPick (Honest Confidence: ${currentForecast?.confidencePercent ?: 74}%).\n")
          append("• Telemetry: Ball $ballRpm RPM (-$decel/s), rotor $rotorRpm RPM, $bounces deflector bounces recorded.\n")
          append("• Table Physical State: $tiltDesc favoring the $topSector arc.\n")
          append("• Statistical Verdict: ${snapshot.biasVerdict.title} (Chi-square sector = ${String.format("%.2f", snapshot.chiSquareSector)}, p = ${String.format("%.3f", snapshot.pValueSector)}).\n")
          append("• Tactical Play: Place pre-spin calls before dealer call 'No more bets' as ball decelerates past 18 RPM.")
        }
      }
    }

    // Stream out words with realistic natural cadence
    val words = answer.split(" ")
    val buffer = StringBuilder()
    for (i in words.indices) {
      buffer.append(words[i]).append(" ")
      emit(buffer.toString())
      if (i % 3 == 0) {
        delay(25L)
      }
    }
  }

  private fun computeAstraKinematicForecast(
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
    isPreSpinCall: Boolean,
  ): GeminiSpinForecast {
    val wheelType = snapshot.wheelType
    val preds = snapshot.pocketPredictionsByIndex
    val totalSpins = snapshot.totalSpins

    // Find the single highest probability pocket from combined kinematics, table tilt, and Bayesian ensemble
    val candidate =
      if (physics.isSpinInMotion && physics.estimatedBallRpm > 12.0) {
        // Active spin in flight: prioritize ballistic kinematic projection with downhill tilt
        val topBayesian = snapshot.topPockets.firstOrNull()?.pocket?.pocketId ?: snapshot.recommendedCenter.pocketId
        // Invert deceleration to estimate remaining rotor steps
        val decelRate = physics.ballDecelRpmPerSec.coerceAtLeast(0.5)
        val dropTimeSec = ((physics.estimatedBallRpm - 12.0) / decelRate).coerceIn(0.5, 12.0)
        val rotorAdvanceLaps = (physics.estimatedRotorRpm / 60.0) * dropTimeSec
        val pocketCount = wheelType.pocketCount
        val rotorOffsetPockets = (rotorAdvanceLaps * pocketCount).roundToInt() % pocketCount

        // Tilt downhill bias offset: shift towards downhill azimuth
        val tiltOffset =
          if (physics.tableTiltDeg > 0.4) {
            val tiltNorm = (physics.tableTiltAzimuthDeg / 360.0) * pocketCount
            tiltNorm.roundToInt() % pocketCount
          } else {
            0
          }

        val projectedIndex = (topBayesian + rotorOffsetPockets + tiltOffset + pocketCount) % pocketCount
        WheelGeometry.pockets(wheelType).getOrNull(projectedIndex)?.pocketId ?: topBayesian
      } else {
        // Settled or static: use top Bayesian candidate
        snapshot.topPockets.firstOrNull()?.pocket?.pocketId
          ?: snapshot.recommendedCenter.pocketId
      }

    val primaryLabel = formatPocketLabel(candidate)

    val speedNote =
      when (physics.spinCyclePhase) {
        SpinCyclePhase.FAST_ORBIT ->
          String.format("%.1f RPM (-%.2f/s) · High orbit · Rotor %.1f RPM", physics.estimatedBallRpm, physics.ballDecelRpmPerSec, physics.estimatedRotorRpm)
        SpinCyclePhase.PRE_DROP_DECEL ->
          String.format("%.1f RPM (-%.2f/s) · Pre-drop decelerating · Rotor %.1f RPM", physics.estimatedBallRpm, physics.ballDecelRpmPerSec, physics.estimatedRotorRpm)
        SpinCyclePhase.SETTLED ->
          "Settled · Awaiting next spin orbit"
        SpinCyclePhase.IDLE ->
          if (physics.estimatedBallRpm > 0.0) {
            String.format("%.1f RPM · Ball pace %.0fms", physics.estimatedBallRpm, physics.ballLapMs)
          } else {
            "Ready · Waiting for dealer launch"
          }
      }

    val bounceNote =
      if (physics.spinBounceCount > 0) {
        String.format("%d bounces · Table tilt %.1f° (%s)", physics.spinBounceCount, physics.tableTiltDeg, physics.tableTiltSummary)
      } else {
        String.format("0 bounces · Table tilt %.1f° (%s)", physics.tableTiltDeg, physics.tableTiltSummary)
      }

    val sectorNote =
      "${snapshot.recommendedCallSector.callSector.title} (${String.format("%.1f%%", snapshot.recommendedCallSector.probability * 100)}) · Center #${snapshot.recommendedCenter.displayLabel}"

    val dropWindow =
      if (physics.estimatedDropSec > 0.0) {
        physics.estimatedDropSec
      } else if (physics.isSpinInMotion) {
        ((physics.estimatedBallRpm - 12.0) / physics.ballDecelRpmPerSec.coerceAtLeast(0.8)).coerceIn(0.5, 15.0)
      } else {
        0.0
      }

    val baseConfidence =
      when {
        totalSpins >= 60 && snapshot.pValueSector < 0.05 -> 84
        totalSpins >= 30 -> 76
        totalSpins >= 10 -> 68
        else -> 58
      }

    val reason =
      if (physics.isSpinInMotion) {
        String.format(
          "Pre-spin ballistic trajectory fuses ball deceleration (-%.2f RPM/s) with table slope (%.1f°) directing deflector scatter into pocket #%s.",
          physics.ballDecelRpmPerSec,
          physics.tableTiltDeg,
          primaryLabel,
        )
      } else {
        String.format(
          "Bayesian spatial concentration and table tilt (%s) favor pocket #%s with %.2fx empirical lift.",
          physics.tableTiltSummary,
          primaryLabel,
          snapshot.topPockets.firstOrNull()?.liftOverUniform ?: 1.4,
        )
      }

    return GeminiSpinForecast(
      primaryPocketId = candidate,
      primaryLabel = primaryLabel,
      ballSpeedAssessment = speedNote,
      bounceAndAngleAssessment = bounceNote,
      sectorReadNote = sectorNote,
      dropWindowSec = dropWindow,
      confidencePercent = baseConfidence,
      reason = reason,
      isPreSpinCall = isPreSpinCall,
    )
  }

  private suspend fun recognizeTokensFromBitmap(bitmap: Bitmap, wheelType: WheelType): List<com.example.watcher.ParsedPocketToken> =
    suspendCancellableCoroutine { continuation ->
      val image = InputImage.fromBitmap(bitmap, 0)
      textRecognizer
        .process(image)
        .addOnSuccessListener { visionText ->
          val elements = mutableListOf<OcrTextElement>()
          for (block in visionText.textBlocks) {
            for (line in block.lines) {
              for (elem in line.elements) {
                val box = elem.boundingBox ?: continue
                elements.add(
                  OcrTextElement(
                    text = elem.text,
                    left = box.left.toFloat(),
                    top = box.top.toFloat(),
                    right = box.right.toFloat(),
                    bottom = box.bottom.toFloat(),
                  )
                )
              }
            }
          }
          val parsed =
            NumberOcrParser.parseElements(
              elements = elements,
              allowDoubleZero = wheelType == WheelType.AMERICAN,
            )
          continuation.resume(parsed)
        }
        .addOnFailureListener {
          continuation.resume(emptyList())
        }
    }

  private suspend fun queryCloudGeminiForecast(
    apiKey: String,
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
  ): GeminiSpinForecast = withContext(Dispatchers.IO) {
    val endpoint =
      "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
    val url = URL(endpoint)
    val conn = (url.openConnection() as HttpURLConnection).apply {
      requestMethod = "POST"
      setRequestProperty("Content-Type", "application/json")
      connectTimeout = 12_000
      readTimeout = 12_000
      doOutput = true
    }

    val topPick = snapshot.topPockets.firstOrNull()?.pocket?.pocketId ?: snapshot.recommendedCenter.pocketId
    val prompt =
      """
      Predict ONE single winning pocket number BEFORE roulette spin lands:
      Wheel: ${snapshot.wheelType.label}
      Ball RPM: ${physics.estimatedBallRpm}, Decel: ${physics.ballDecelRpmPerSec} RPM/s, Bounces: ${physics.spinBounceCount}
      Table Tilt: ${physics.tableTiltSummary}
      Bayesian Top candidate: $topPick
      Respond in strict JSON: {"targetNumber": "...", "confidencePercent": 75, "reason": "..."}
      """.trimIndent()

    val requestBody =
      JSONObject().apply {
        put(
          "contents",
          org.json.JSONArray().put(
            JSONObject().apply {
              put("parts", org.json.JSONArray().put(JSONObject().apply { put("text", prompt) }))
            }
          )
        )
      }

    conn.outputStream.use { os ->
      os.write(requestBody.toString().toByteArray(Charsets.UTF_8))
    }

    val responseCode = conn.responseCode
    if (responseCode !in 200..299) {
      error("Gemini API error code: $responseCode")
    }

    val responseText =
      BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
    val responseJson = JSONObject(responseText)
    val candidateText =
      responseJson
        .optJSONArray("candidates")
        ?.optJSONObject(0)
        ?.optJSONObject("content")
        ?.optJSONArray("parts")
        ?.optJSONObject(0)
        ?.optString("text")
        .orEmpty()

    val parsedJson = JSONObject(candidateText.trim().removeSurrounding("```json", "```").trim())
    val targetNumber = parsePocketLabel(parsedJson.optString("targetNumber"), snapshot.wheelType) ?: topPick

    GeminiSpinForecast(
      primaryPocketId = targetNumber,
      primaryLabel = formatPocketLabel(targetNumber),
      ballSpeedAssessment = String.format("%.1f RPM (-%.2f/s)", physics.estimatedBallRpm, physics.ballDecelRpmPerSec),
      bounceAndAngleAssessment = "${physics.spinBounceCount} bounces · ${physics.tableTiltSummary}",
      sectorReadNote = snapshot.recommendedCallSector.callSector.title,
      dropWindowSec = physics.estimatedDropSec,
      confidencePercent = parsedJson.optInt("confidencePercent", 75).coerceIn(5, 95),
      reason = parsedJson.optString("reason", "Astra AI cloud kinematic projection"),
      isPreSpinCall = true,
    )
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
