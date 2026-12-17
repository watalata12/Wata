package com.example.ai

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
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

data class GeminiSpinForecast(
  val primaryPocketId: Int,
  val primaryLabel: String,
  val ballSpeedAssessment: String,
  val bounceAndAngleAssessment: String,
  val confidencePercent: Int,
  val reason: String,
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
              description = "Single highest-probability pocket number ('0'..'36' or '00')",
            ),
          "ballSpeedNote" to
            Schema.string(
              description = "Short reading of ball velocity & rotor pace (e.g. 'Decelerating · 24 RPM')",
            ),
          "bounceAndAngleNote" to
            Schema.string(
              description = "Short reading of ball bounce/scatter & table tilt angle",
            ),
          "confidencePercent" to
            Schema.integer(
              description = "Honest statistical confidence percentage between 5 and 95",
            ),
          "reason" to
            Schema.string(
              description =
                "1-2 concise plain-English sentences explaining why this single number was chosen",
            ),
        ),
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
              description = "Current prominent winning number shown on screen if visible, otherwise empty string",
            ),
          "targetNumber" to
            Schema.string(
              description = "Single highest-probability next-spin pocket number ('0'..'36' or '00')",
            ),
          "ballSpeedNote" to
            Schema.string(
              description = "Visual reading of ball speed, rotor rotation, and drop timing across frames",
            ),
          "bounceAndAngleNote" to
            Schema.string(
              description = "Visual + sensor reading of ball bounce/deflector jump and table tilt angle",
            ),
          "confidencePercent" to
            Schema.integer(description = "Honest statistical confidence between 5 and 95"),
          "reason" to
            Schema.string(description = "1-2 concise sentences explaining this single-number call"),
        ),
      optionalProperties = listOf("latestResult"),
    )

  private val systemPrompt =
    "You are WheelPulse AI, an advanced roulette kinematics, visual wheel-tracking, and bias analyst. " +
      "You analyze ball orbit velocity, rotor angular speed, deflector bounce/jump scatter, table tilt angle, " +
      "and Bayesian/EWMA/Markov statistical bias to output ONE SINGLE target pocket number. " +
      "Be concise and honest: never guarantee outcomes on random/RNG wheels."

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
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot = PhysicsTelemetrySnapshot(),
  ): GeminiSpinForecast {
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
      Wheel: ${wheelType.label} (${wheelType.pocketCount} pockets)
      Total logged spins: ${snapshot.totalSpins}
      Recent spins (newest first): ${if (recentLabels.isEmpty()) "None yet" else recentLabels.joinToString(", ")}
      Math Ensemble Top Candidates: $topEnsemble
      Bias Diagnostics: verdict=${snapshot.biasVerdict.title}, chi2Sector=${String.format("%.2f", snapshot.chiSquareSector)}, pSector=${String.format("%.3f", snapshot.pValueSector)}
      Screen Motion Physics: state=${physics.estimatedBallSpeedLabel}, ballMotionEnergy=${String.format("%.2f", physics.ballMotionEnergy)}, rotorMotionEnergy=${String.format("%.2f", physics.rotorMotionEnergy)}, bounceImpulse=${String.format("%.2f", physics.bounceImpulseIndex)}
      Table Angle Sensor: tilt=${String.format("%.1f", physics.tableTiltDeg)} deg, azimuth=${String.format("%.0f", physics.tableTiltAzimuthDeg)} deg

      Select ONE SINGLE targetNumber for the next spin using all physics, tilt, and statistical signals.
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
      throw IllegalStateException("Gemini AI returned an empty forecast.")
    }

    return parseForecastJson(JSONObject(jsonString), wheelType, snapshot)
  }

  suspend fun analyzeScreenAndPredict(
    frames: List<Bitmap>,
    wheelType: WheelType,
    existingSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
  ): GeminiVisionScanResult {
    require(frames.isNotEmpty()) { "At least one screen frame is required." }

    val existingLabels =
      existingSpins.takeLast(20).reversed().map { spin ->
        if (spin.pocketId == WheelGeometry.DOUBLE_ZERO_ID) "00" else spin.pocketId.toString()
      }

    val promptText =
      """
      Examine these ${frames.size} sequential screen frame(s) (~400ms apart, oldest to newest) of a roulette table (${wheelType.label}).
      Ignore any floating 'WheelPulse' / 'NEXT NUMBER' overlay card if visible.
      Measured device & motion sensors:
      - Motion phase: ${physics.estimatedBallSpeedLabel} (ballEnergy=${String.format("%.2f", physics.ballMotionEnergy)}, rotorEnergy=${String.format("%.2f", physics.rotorMotionEnergy)})
      - Deflector bounce/jump impulse: ${String.format("%.2f", physics.bounceImpulseIndex)}
      - Table tilt sensor: ${String.format("%.1f", physics.tableTiltDeg)} deg @ ${String.format("%.0f", physics.tableTiltAzimuthDeg)} deg

      Tasks:
      1. Extract ALL visible recent winning numbers / history strip numbers (newest to oldest).
      2. Identify the current prominent winning result number if settled and visible.
      3. Inspect ball speed & direction across frames, rotor movement, ball bounce/jump scatter, and table/camera angle.
      4. Combine with already-logged recent spins [${existingLabels.joinToString(", ")}] and pick ONE SINGLE targetNumber.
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
      throw IllegalStateException("Gemini Vision returned an empty response.")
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

    val forecast = parseForecastJson(json, wheelType, fallbackSnapshot = null)
    return GeminiVisionScanResult(
      visibleHistoryPocketIds = historyIds,
      latestResultPocketId = latestResultId,
      forecast = forecast,
    )
  }

  private fun parseForecastJson(
    json: JSONObject,
    wheelType: WheelType,
    fallbackSnapshot: PredictionSnapshot?,
  ): GeminiSpinForecast {
    val defaultCenter =
      fallbackSnapshot?.topPockets?.firstOrNull()?.pocket?.pocketId
        ?: fallbackSnapshot?.recommendedCenter?.pocketId
        ?: 0
    val primaryId =
      parsePocketLabel(json.optString("targetNumber"), wheelType) ?: defaultCenter
    val primaryLabel = formatPocketLabel(primaryId)

    val speedNote =
      json.optString("ballSpeedNote").takeIf { it.isNotBlank() } ?: "Standard orbit"
    val bounceNote =
      json.optString("bounceAndAngleNote").takeIf { it.isNotBlank() } ?: "Normal scatter"
    val confidence = json.optInt("confidencePercent", 15).coerceIn(5, 95)
    val reason =
      json.optString("reason").takeIf { it.isNotBlank() }
        ?: "Selected single pocket from combined ball motion, table tilt, and wheel bias math."

    return GeminiSpinForecast(
      primaryPocketId = primaryId,
      primaryLabel = primaryLabel,
      ballSpeedAssessment = speedNote,
      bounceAndAngleAssessment = bounceNote,
      confidencePercent = confidence,
      reason = reason,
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
