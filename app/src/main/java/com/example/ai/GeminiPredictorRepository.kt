package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.engine.PredictionSnapshot
import com.example.engine.SpinObservation
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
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
  val backupPocketIds: List<Int>,
  val backupLabels: List<String>,
  val sectorCall: String,
  val outsideCall: String,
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
          "primaryNumber" to
            Schema.string(description = "Top single roulette pocket pick ('0'..'36' or '00')"),
          "backupNumbers" to
            Schema.array(
              items = Schema.string(),
              description = "4 complementary backup pocket numbers around the target wheel zone",
            ),
          "sectorCall" to
            Schema.string(description = "Short wheel sector call such as '17 ± 2 · Voisins'"),
          "outsideCall" to
            Schema.string(description = "Short outside call such as 'RED · HIGH'"),
          "confidencePercent" to
            Schema.integer(
              description = "Honest statistical confidence percentage between 5 and 95",
            ),
          "reason" to
            Schema.string(
              description =
                "1-2 concise plain-English sentences explaining the math/bias signal; note honestly if sample is uniform or small",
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
              description = "Most prominent current winning number shown on screen, if visible",
              nullable = true,
            ),
          "primaryNumber" to
            Schema.string(description = "Top single next-spin pocket pick ('0'..'36' or '00')"),
          "backupNumbers" to
            Schema.array(
              items = Schema.string(),
              description = "4 complementary backup pocket numbers",
            ),
          "sectorCall" to Schema.string(description = "Short wheel sector call"),
          "outsideCall" to Schema.string(description = "Short outside call"),
          "confidencePercent" to
            Schema.integer(description = "Honest statistical confidence between 5 and 95"),
          "reason" to
            Schema.string(description = "1-2 concise sentences explaining what was read and predicted"),
        ),
      optionalProperties = listOf("latestResult"),
    )

  private val systemPrompt =
    "You are WheelPulse AI, a precision roulette telemetry and probability analyst. " +
      "Analyze observed spin sequences, Bayesian/EWMA/Markov sector scores, and wheel geometry " +
      "to suggest the highest-signal next-spin pocket and 4 neighboring backup pockets. " +
      "Be strictly honest: never claim guaranteed wins on random/RNG wheels; reflect true statistical confidence."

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

    val sectorSummary =
      snapshot.sectorStats.joinToString(", ") { s ->
        "${s.title}: obs=${s.observedCount}/${String.format("%.1f", s.expectedCount)} (z=${String.format("%.2f", s.zScore)})"
      }

    val prompt =
      """
      Wheel: ${wheelType.label} (${wheelType.pocketCount} pockets)
      Total logged spins: ${snapshot.totalSpins}
      Recent spins (newest first): ${if (recentLabels.isEmpty()) "None yet" else recentLabels.joinToString(", ")}
      Math Ensemble Top 5: $topEnsemble
      Best 5-Pocket Cluster: ${snapshot.recommendedCenter.displayLabel} ± 2 (${snapshot.recommendedNeighbors.joinToString(", ") { it.displayLabel }}) prob=${String.format("%.1f%%", snapshot.neighborClusterProbability * 100)}
      Recommended Call Sector: ${snapshot.recommendedCallSector.callSector.title}
      Bias Diagnostics: verdict=${snapshot.biasVerdict.title}, chi2Sector=${String.format("%.2f", snapshot.chiSquareSector)}, pSector=${String.format("%.3f", snapshot.pValueSector)}, KL=${String.format("%.4f", snapshot.klDivergence)}
      6-Sector Z-Scores: $sectorSummary
      Outside probabilities: Red=${String.format("%.1f%%", snapshot.outsideBets.redProb * 100)}, Black=${String.format("%.1f%%", snapshot.outsideBets.blackProb * 100)}, High=${String.format("%.1f%%", snapshot.outsideBets.highProb * 100)}, Low=${String.format("%.1f%%", snapshot.outsideBets.lowProb * 100)}

      Produce the next-spin forecast JSON grounded in these mathematical signals.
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
    bitmap: Bitmap,
    wheelType: WheelType,
    existingSpins: List<SpinObservation>,
  ): GeminiVisionScanResult {
    val existingLabels =
      existingSpins.takeLast(20).reversed().map { spin ->
        if (spin.pocketId == WheelGeometry.DOUBLE_ZERO_ID) "00" else spin.pocketId.toString()
      }

    val promptText =
      """
      Examine this Android screen image from a roulette table or stream (${wheelType.label}).
      Ignore any floating 'WheelPulse' / 'NEXT CALL' overlay card if visible.
      1. Extract ALL visible recent winning numbers / history strip numbers (newest to oldest).
      2. Identify the current prominent winning result number if shown.
      3. Given these already-logged recent numbers [${existingLabels.joinToString(", ")}], output your best next-spin prediction (primaryNumber + 4 backupNumbers + sectorCall + outsideCall + honest confidencePercent + concise reason).
      """.trimIndent()

    val promptContent = content {
      image(bitmap)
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
    val defaultCenter = fallbackSnapshot?.recommendedCenter?.pocketId ?: 0
    val primaryId =
      parsePocketLabel(json.optString("primaryNumber"), wheelType) ?: defaultCenter
    val primaryLabel = formatPocketLabel(primaryId)

    val backupArray = json.optJSONArray("backupNumbers")
    val parsedBackups =
      buildList {
        if (backupArray != null) {
          for (i in 0 until backupArray.length()) {
            parsePocketLabel(backupArray.optString(i), wheelType)?.let { id ->
              if (id != primaryId && id !in this) add(id)
            }
          }
        }
      }

    val finalBackups =
      if (parsedBackups.size >= 4) {
        parsedBackups.take(4)
      } else {
        val neighbors =
          WheelGeometry.neighbors(wheelType, primaryId, radius = 2)
            .map { it.pocketId }
            .filter { it != primaryId }
        (parsedBackups + neighbors).distinct().take(4)
      }

    val sectorCall =
      json.optString("sectorCall").takeIf { it.isNotBlank() }
        ?: "$primaryLabel ± 2 · ${WheelGeometry.callSectorForPocket(primaryId).title}"
    val outsideCall =
      json.optString("outsideCall").takeIf { it.isNotBlank() } ?: "Balanced Table"
    val confidence = json.optInt("confidencePercent", 15).coerceIn(5, 95)
    val reason =
      json.optString("reason").takeIf { it.isNotBlank() }
        ?: "Combined Bayesian spatial smoothing, recency weighting, and wheel sector geometry."

    return GeminiSpinForecast(
      primaryPocketId = primaryId,
      primaryLabel = primaryLabel,
      backupPocketIds = finalBackups,
      backupLabels = finalBackups.map(::formatPocketLabel),
      sectorCall = sectorCall,
      outsideCall = outsideCall,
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
