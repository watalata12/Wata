package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.example.engine.PredictionSnapshot
import com.example.engine.SpinObservation
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import com.example.watcher.PhysicsTelemetrySnapshot
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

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
  private const val TAG = "GeminiPredictorRepo"
  private const val PRIMARY_TIMEOUT_MS = 25_000L
  private const val FALLBACK_TIMEOUT_MS = 35_000L

  private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
  private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
  private val TRANSIENT_SERVER_ERROR_PHRASES =
    listOf(
      "unavailable",
      "overloaded",
      "high demand",
      "resource exhausted",
      "resource_exhausted",
      "quota",
      "rate limit",
      "too many requests",
      "deadline exceeded",
    )

  private val forecastSchema =
    Schema.obj(
      properties =
        mapOf(
          "targetNumber" to
            Schema.string(
              description = "Single highest-probability pocket number BEFORE the spin lands ('0'..'36' or '00')",
            ),
          "ballSpeedNote" to
            Schema.string(
              description = "Ball RPM, deceleration rate, and rotor speed summary (e.g. '31.4 RPM (-2.2/s) · Rotor 11 RPM')",
            ),
          "bounceAndAngleNote" to
            Schema.string(
              description = "Observed ball bounces count/impulse AND inferred roulette table tilt angle (e.g. '3 bounces · Table ~0.9° → #17-25')",
            ),
          "sectorReadNote" to
            Schema.string(
              description = "Wheel sector & clock arc summary (e.g. 'Zero/Voisins arc · +1.4x lift')",
            ),
          "dropWindowSec" to
            Schema.double(
              description = "Estimated seconds until ball drop/scatter (0.0 if settled or idle)",
            ),
          "confidencePercent" to
            Schema.integer(
              description = "Honest statistical confidence percentage between 5 and 95",
            ),
          "reason" to
            Schema.string(
              description = "1-2 concise plain-English sentences explaining why this single number was predicted BEFORE the drop",
            ),
        ),
      optionalProperties = listOf("sectorReadNote", "dropWindowSec"),
    )

  private val visionScanSchema =
    Schema.obj(
      properties =
        mapOf(
          "visibleHistoryNewestFirst" to
            Schema.array(
              items = Schema.string(),
              description =
                "All visible roulette history/recent winning numbers on screen ordered newest to oldest ('0'..'36' or '00')",
            ),
          "latestResult" to
            Schema.string(
              description = "Current prominent winning number shown on screen ONLY if spin is settled, otherwise empty string",
            ),
          "targetNumber" to
            Schema.string(
              description = "Single highest-probability NEXT-SPIN pocket number predicted BEFORE the ball lands ('0'..'36' or '00')",
            ),
          "ballSpeedNote" to
            Schema.string(
              description = "Exact ball speed (RPM/lap pace), deceleration slope, and rotor speed across the frames",
            ),
          "bounceAndAngleNote" to
            Schema.string(
              description = "Ball bounce count/scatter at deflectors AND inferred roulette TABLE tilt/slope (never user phone tilt)",
            ),
          "sectorReadNote" to
            Schema.string(
              description = "Dominant physical wheel sector/downhill pocket cluster alignment",
            ),
          "dropWindowSec" to
            Schema.double(
              description = "Estimated seconds until ball drop (0.0 if settled or unknown)",
            ),
          "confidencePercent" to
            Schema.integer(description = "Honest statistical confidence between 5 and 95"),
          "reason" to
            Schema.string(description = "1-2 concise sentences explaining this single-number pre-spin call"),
        ),
      optionalProperties = listOf("latestResult", "sectorReadNote", "dropWindowSec"),
    )

  private val systemPrompt =
    "You are WheelPulse Astra AI, an advanced roulette wheel kinematics and Bayesian bias analyst. " +
      "Your job is to predict ONE SINGLE target pocket number BEFORE the spin finishes landing. " +
      "Estimate the ROULETTE TABLE's own tilt from wheel ellipse geometry, rim deceleration asymmetry, " +
      "deflector bounce zones, and drop-sector distribution — NEVER the user's phone orientation. " +
      "Fuse ball RPM, deceleration RPM/s, bounce count, rotor RPM, table slope, and Bayesian/EWMA/Markov math. " +
      "Be crisp and honest: never guarantee outcomes on random/RNG wheels."

  private fun buildForecastModel(modelName: String, level: ThinkingLevel): GenerativeModel =
    Firebase.ai.generativeModel(
      modelName = modelName,
      generationConfig =
        generationConfig {
          responseMimeType = "application/json"
          responseSchema = forecastSchema
          maxOutputTokens = 4096
          thinkingConfig = thinkingConfig { thinkingLevel = level }
        },
      systemInstruction = content { text(systemPrompt) },
    )

  private fun buildVisionModel(modelName: String, level: ThinkingLevel): GenerativeModel =
    Firebase.ai.generativeModel(
      modelName = modelName,
      generationConfig =
        generationConfig {
          responseMimeType = "application/json"
          responseSchema = visionScanSchema
          maxOutputTokens = 4096
          thinkingConfig = thinkingConfig { thinkingLevel = level }
        },
      systemInstruction = content { text(systemPrompt) },
    )

  private fun buildChatModel(modelName: String, level: ThinkingLevel): GenerativeModel =
    Firebase.ai.generativeModel(
      modelName = modelName,
      generationConfig =
        generationConfig {
          maxOutputTokens = 2048
          thinkingConfig = thinkingConfig { thinkingLevel = level }
        },
      systemInstruction = content { text(systemPrompt) },
    )

  private val primaryForecastModel by lazy {
    buildForecastModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
  }

  private val fallbackForecastModel by lazy {
    buildForecastModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
  }

  private val primaryVisionModel by lazy {
    buildVisionModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
  }

  private val fallbackVisionModel by lazy {
    buildVisionModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
  }

  private val primaryChatModel by lazy {
    buildChatModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
  }

  private val fallbackChatModel by lazy {
    buildChatModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
  }

  private fun requireFirebaseReady(context: Context) {
    if (!ensureFirebaseInitialized(context)) {
      throw IllegalStateException(
        "Firebase config is missing in this APK build. Download the APK directly from AI Studio's Build menu, or add app/google-services.json to your GitHub repo.",
      )
    }
  }

  private fun isTransientAiFailure(e: Exception): Boolean {
    if (e is RequestTimeoutException || e is QuotaExceededException) {
      return true
    }
    if (e is ServerException) {
      val message = e.message.orEmpty().lowercase()
      if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
        return false
      }
      return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
        TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
    }
    return false
  }

  private suspend fun <T> runWithFallback(
    primary: GenerativeModel,
    fallback: GenerativeModel,
    block: suspend (GenerativeModel) -> T,
  ): T {
    try {
      return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
    } catch (e: TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (!isTransientAiFailure(e)) {
        throw e
      }
      Log.w(TAG, "Primary model hit transient error; falling back", e)
    }
    return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
  }

  suspend fun predictNextSpin(
    context: Context,
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot = PhysicsTelemetrySnapshot(),
  ): GeminiSpinForecast {
    requireFirebaseReady(context)
    val wheelType = snapshot.wheelType
    val recentLabels =
      recentSpins.takeLast(30).reversed().map { spin ->
        if (spin.pocketId == WheelGeometry.DOUBLE_ZERO_ID) "00" else spin.pocketId.toString()
      }

    val topEnsemble =
      snapshot.topPockets.joinToString(", ") { item ->
        "${item.pocket.displayLabel}(${String.format("%.2f%%", item.ensembleProb * 100)}, obs=${item.observedCount}, lift=${String.format("%.2fx", item.liftOverUniform)})"
      }

    val prompt =
      """
      PREDICT THE NEXT NUMBER BEFORE THE SPIN LANDS:
      Wheel: ${wheelType.label} (${wheelType.pocketCount} pockets)
      Total logged spins: ${snapshot.totalSpins}
      Recent spins (newest first): ${if (recentLabels.isEmpty()) "None yet" else recentLabels.joinToString(", ")}
      Math Ensemble Top Candidates: $topEnsemble
      Recommended Neighbor Sector: ${snapshot.recommendedCenter.displayLabel} +/- 2 (${snapshot.recommendedCallSector.callSector.title})
      Bias Diagnostics: verdict=${snapshot.biasVerdict.title}, chi2Sector=${String.format("%.2f", snapshot.chiSquareSector)}, pSector=${String.format("%.3f", snapshot.pValueSector)}, klDiv=${String.format("%.4f", snapshot.klDivergence)}
      Roulette Ball Speed & Rotor Physics: phase=${physics.spinCyclePhase.label}, ballRPM=${String.format("%.1f", physics.estimatedBallRpm)}, lapMs=${String.format("%.0f", physics.ballLapMs)}, decel=${String.format("%.2f", physics.ballDecelRpmPerSec)} RPM/s, rotorRPM=${String.format("%.1f", physics.estimatedRotorRpm)}, estDropSec=${String.format("%.1f", physics.estimatedDropSec)}s
      Ball Bounces: ${physics.spinBounceCount} discrete deflector/fret bounces in current spin (jumpEnergy=${String.format("%.2f", physics.bounceImpulseIndex)})
      Inferred ROULETTE TABLE Tilt (wheel-plane, NOT user phone): ${physics.tableTiltSummary} (slope=${String.format("%.2f", physics.tableTiltDeg)}°, azimuth=${String.format("%.0f", physics.tableTiltAzimuthDeg)}°)

      Synthesize ALL table physics & statistical signals and return ONE SINGLE pre-spin targetNumber.
      """.trimIndent()

    val jsonString =
      runWithFallback(primaryForecastModel, fallbackForecastModel) { model ->
        val buffer = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
          buffer.append(chunk.text.orEmpty())
        }
        buffer.toString()
      }

    if (jsonString.isBlank()) {
      throw IllegalStateException("Astra AI returned an empty forecast.")
    }

    return parseForecastJson(JSONObject(jsonString), wheelType, snapshot, isPreSpinCall = true)
  }

  suspend fun analyzeScreenAndPredict(
    context: Context,
    frames: List<Bitmap>,
    wheelType: WheelType,
    existingSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
    isPreSpinTrigger: Boolean = true,
  ): GeminiVisionScanResult {
    requireFirebaseReady(context)
    require(frames.isNotEmpty()) { "At least one screen frame is required." }

    val existingLabels =
      existingSpins.takeLast(20).reversed().map { spin ->
        if (spin.pocketId == WheelGeometry.DOUBLE_ZERO_ID) "00" else spin.pocketId.toString()
      }

    val promptText =
      """
      PRE-SPIN VISUAL KINEMATICS & TABLE TILT ANALYSIS:
      Examine these ${frames.size} sequential screen frame(s) (~450ms apart, oldest to newest) of a roulette table (${wheelType.label}).
      Ignore any floating 'WheelPulse' / 'NEXT NUMBER' / 'ASTRA' overlay card if visible.
      Measured visual telemetry:
      - Ball & Rotor Speed: ${physics.spinCyclePhase.label}, ballRPM=${String.format("%.1f", physics.estimatedBallRpm)}, lap=${String.format("%.0f", physics.ballLapMs)}ms, decel=${String.format("%.2f", physics.ballDecelRpmPerSec)} RPM/s, rotorRPM=${String.format("%.1f", physics.estimatedRotorRpm)}, dropIn=${String.format("%.1f", physics.estimatedDropSec)}s
      - Bounces detected this spin: ${physics.spinBounceCount} bounces (impulse=${String.format("%.2f", physics.bounceImpulseIndex)})
      - Wheel-plane inferred TABLE tilt (NOT phone orientation): ${physics.tableTiltSummary}

      Tasks:
      1. Inspect the ball's orbit position across frames to measure its exact travel speed, deceleration, and rotor counter-rotation.
      2. Observe the roulette wheel ellipse & rim deceleration/scatter to estimate the ROULETTE TABLE's own tilt/downhill drop side.
      3. Count/assess deflector & fret bounces.
      4. Extract visible history numbers (newest to oldest) and combine with [${existingLabels.joinToString(", ")}] to predict ONE SINGLE targetNumber BEFORE the ball finishes landing.
      """.trimIndent()

    val promptContent = content {
      frames.takeLast(3).forEachIndexed { idx, frame ->
        text("Frame ${idx + 1}:")
        image(frame)
      }
      text(promptText)
    }

    val jsonString =
      runWithFallback(primaryVisionModel, fallbackVisionModel) { model ->
        val buffer = StringBuilder()
        model.generateContentStream(promptContent).collect { chunk ->
          buffer.append(chunk.text.orEmpty())
        }
        buffer.toString()
      }

    if (jsonString.isBlank()) {
      throw IllegalStateException("Astra Vision returned an empty response.")
    }

    val json = JSONObject(jsonString)
    val historyArray = json.optJSONArray("visibleHistoryNewestFirst")
    val historyIds =
      buildList {
        if (historyArray != null) {
          for (i in 0 until historyArray.length()) {
            parsePocketLabel(historyArray.optString(i), wheelType)?.let { add(it) }
          }
        }
      }

    val latestResultId =
      json.optString("latestResult", "").takeIf { it.isNotBlank() && it != "null" }?.let {
        parsePocketLabel(it, wheelType)
      }

    val forecast = parseForecastJson(json, wheelType, fallbackSnapshot = null, isPreSpinCall = isPreSpinTrigger)
    return GeminiVisionScanResult(
      visibleHistoryPocketIds = historyIds,
      latestResultPocketId = latestResultId,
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
    requireFirebaseReady(context)
    val recentLabels =
      recentSpins.takeLast(25).reversed().map { spin ->
        if (spin.pocketId == WheelGeometry.DOUBLE_ZERO_ID) "00" else spin.pocketId.toString()
      }
    val topCandidates =
      snapshot.topPockets.take(5).joinToString(", ") { item ->
        "${item.pocket.displayLabel}(${String.format("%.1f%%", item.ensembleProb * 100)}, ${item.observedCount}x)"
      }
    val currentPick = currentForecast?.primaryLabel ?: snapshot.recommendedCenter.displayLabel

    val prompt =
      """
      Context:
      - Wheel: ${snapshot.wheelType.label}, logged spins=${snapshot.totalSpins}
      - Pre-Spin 1-Number Call: $currentPick
      - Recent outcomes (newest first): ${if (recentLabels.isEmpty()) "None" else recentLabels.joinToString(", ")}
      - Math Ensemble Top 5: $topCandidates
      - Bias Diagnostics: ${snapshot.biasVerdict.title}, pSector=${String.format("%.3f", snapshot.pValueSector)}, chi2=${String.format("%.2f", snapshot.chiSquareSector)}, KL=${String.format("%.4f", snapshot.klDivergence)}
      - Roulette Ball & Rotor Physics: ${physics.spinCyclePhase.label}, ballRPM=${String.format("%.1f", physics.estimatedBallRpm)}, decel=${String.format("%.2f", physics.ballDecelRpmPerSec)}/s, rotorRPM=${String.format("%.1f", physics.estimatedRotorRpm)}, bounces=${physics.spinBounceCount} (jump=${String.format("%.2f", physics.bounceImpulseIndex)})
      - Inferred Roulette Table Tilt: ${physics.tableTiltSummary}

      User Question: $question

      Reply in 2-4 concise, sharp bullet points or sentences focused on pre-spin ball speed, bounces, table tilt, and statistical bias honesty.
      """.trimIndent()

    val accumulated = StringBuilder()
    runWithFallback(primaryChatModel, fallbackChatModel) { model ->
      accumulated.clear()
      model.generateContentStream(prompt).collect { chunk ->
        val delta = chunk.text
        if (!delta.isNullOrEmpty()) {
          accumulated.append(delta)
          emit(accumulated.toString())
        }
      }
    }
    if (accumulated.isBlank()) {
      throw IllegalStateException("Astra AI returned an empty answer.")
    }
  }

  private fun parseForecastJson(
    json: JSONObject,
    wheelType: WheelType,
    fallbackSnapshot: PredictionSnapshot?,
    isPreSpinCall: Boolean,
  ): GeminiSpinForecast {
    val defaultCenter =
      fallbackSnapshot?.topPockets?.firstOrNull()?.pocket?.pocketId
        ?: fallbackSnapshot?.recommendedCenter?.pocketId
        ?: 0
    val primaryId =
      parsePocketLabel(json.optString("targetNumber"), wheelType) ?: defaultCenter
    val primaryLabel = formatPocketLabel(primaryId)

    val speedNote =
      json.optString("ballSpeedNote").takeIf { it.isNotBlank() } ?: "Waiting for orbit"
    val bounceNote =
      json.optString("bounceAndAngleNote").takeIf { it.isNotBlank() } ?: "0 bounces · Table flat"
    val sectorNote =
      json.optString("sectorReadNote").takeIf { it.isNotBlank() } ?: ""
    val dropWindow = json.optDouble("dropWindowSec", 0.0).let { if (it.isNaN()) 0.0 else it.coerceIn(0.0, 30.0) }
    val confidence = json.optInt("confidencePercent", 15).coerceIn(5, 95)
    val reason =
      json.optString("reason").takeIf { it.isNotBlank() }
        ?: "Pre-spin single pocket from ball RPM, bounces, inferred table tilt, and wheel bias."

    return GeminiSpinForecast(
      primaryPocketId = primaryId,
      primaryLabel = primaryLabel,
      ballSpeedAssessment = speedNote,
      bounceAndAngleAssessment = bounceNote,
      sectorReadNote = sectorNote,
      dropWindowSec = dropWindow,
      confidencePercent = confidence,
      reason = reason,
      isPreSpinCall = isPreSpinCall,
    )
  }

  fun parsePocketLabel(raw: String?, wheelType: WheelType): Int? {
    val cleaned = raw?.trim().orEmpty()
    if (cleaned.isEmpty()) return null
    if (cleaned == "00") {
      return if (wheelType == WheelType.AMERICAN) WheelGeometry.DOUBLE_ZERO_ID else 0
    }
    val num = cleaned.toIntOrNull() ?: return null
    return if (num in 0..36) num else null
  }

  fun formatPocketLabel(pocketId: Int): String =
    if (pocketId == WheelGeometry.DOUBLE_ZERO_ID) "00" else pocketId.toString()
}
