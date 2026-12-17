package com.example

import com.example.ai.GeminiPredictorRepository
import com.example.data.WheelRepository
import com.example.engine.RoulettePredictorEngine
import com.example.engine.SpinDirection
import com.example.engine.SpinObservation
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import com.example.watcher.NumberOcrParser
import com.example.watcher.OcrTextElement
import com.example.watcher.ParsedPocketToken
import com.example.watcher.SpinStreamDetector
import com.example.watcher.TableTiltEstimator
import com.example.watcher.WatcherDetectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpinStreamDetectorTest {

  @Test
  fun `ocr parser extracts valid pockets and rejects prices, clocks, and hud bounds`() {
    val elements =
      listOf(
        OcrTextElement("$25", 10f, 10f, 60f, 40f),
        OcrTextElement("12:30", 70f, 10f, 130f, 40f),
        OcrTextElement("35x", 140f, 10f, 190f, 40f),
        OcrTextElement("100", 200f, 10f, 250f, 40f),
        OcrTextElement("17", 300f, 100f, 360f, 180f),
        OcrTextElement("00", 380f, 100f, 440f, 180f),
        // Inside HUD exclusion rect (500..700, 50..200)
        OcrTextElement("32", 520f, 80f, 560f, 120f),
      )

    val euTokens =
      NumberOcrParser.parseElements(
        elements = elements,
        allowDoubleZero = false,
        excludeLeft = 500f,
        excludeTop = 50f,
        excludeRight = 700f,
        excludeBottom = 200f,
      )
    assertEquals(listOf(17), euTokens.map { it.pocketId })

    val usTokens =
      NumberOcrParser.parseElements(
        elements = elements,
        allowDoubleZero = true,
        excludeLeft = 500f,
        excludeTop = 50f,
        excludeRight = 700f,
        excludeBottom = 200f,
      )
    assertEquals(listOf(17, WheelGeometry.DOUBLE_ZERO_ID), usTokens.map { it.pocketId })
  }

  @Test
  fun `result popup mode requires stability and catches repeat after absence gap`() {
    val detector = SpinStreamDetector(requiredStabilityFrames = 2, absenceClearFrames = 3)
    val tok17 = listOf(ParsedPocketToken(17, "17", 100f, 100f, 60f, 130f, 130f))

    // Single flicker frame should not log
    assertNull(detector.onFrame(tok17, WatcherDetectionMode.RESULT_POPUP))
    // Second consecutive frame confirms 17
    assertEquals(17, detector.onFrame(tok17, WatcherDetectionMode.RESULT_POPUP))
    // Holding static on screen should not re-log
    assertNull(detector.onFrame(tok17, WatcherDetectionMode.RESULT_POPUP))
    assertNull(detector.onFrame(tok17, WatcherDetectionMode.RESULT_POPUP))

    // 3 empty frames clear active displayed number
    assertNull(detector.onFrame(emptyList(), WatcherDetectionMode.RESULT_POPUP))
    assertNull(detector.onFrame(emptyList(), WatcherDetectionMode.RESULT_POPUP))
    assertNull(detector.onFrame(emptyList(), WatcherDetectionMode.RESULT_POPUP))

    // Same number 17 appears again on next spin -> should catch repeat!
    assertNull(detector.onFrame(tok17, WatcherDetectionMode.RESULT_POPUP))
    assertEquals(17, detector.onFrame(tok17, WatcherDetectionMode.RESULT_POPUP))
  }

  @Test
  fun `history strip mode catches left prepend including back-to-back repeat`() {
    val detector = SpinStreamDetector(requiredStabilityFrames = 2)

    fun strip(vararg nums: Int): List<ParsedPocketToken> =
      nums.mapIndexed { idx, id ->
        ParsedPocketToken(
          pocketId = id,
          displayLabel = id.toString(),
          left = 40f + idx * 50f,
          top = 60f,
          height = 30f,
          centerX = 55f + idx * 50f,
          centerY = 75f,
        )
      }

    // Initial baseline [17, 32, 0] stabilizes without logging historical spins
    assertNull(detector.onFrame(strip(17, 32, 0), WatcherDetectionMode.HISTORY_STRIP))
    assertNull(detector.onFrame(strip(17, 32, 0), WatcherDetectionMode.HISTORY_STRIP))

    // New spin 24 shifts in on the left -> [24, 17, 32, 0]
    assertNull(detector.onFrame(strip(24, 17, 32, 0), WatcherDetectionMode.HISTORY_STRIP))
    assertEquals(24, detector.onFrame(strip(24, 17, 32, 0), WatcherDetectionMode.HISTORY_STRIP))

    // Back-to-back repeat 24 shifts in on the left -> [24, 24, 17, 32]
    assertNull(detector.onFrame(strip(24, 24, 17, 32), WatcherDetectionMode.HISTORY_STRIP))
    assertEquals(24, detector.onFrame(strip(24, 24, 17, 32), WatcherDetectionMode.HISTORY_STRIP))
  }

  @Test
  fun `visible history import deduplicates overlapping tails`() {
    // Existing oldest->newest: [5, 17, 32]
    // Visible board newest->oldest: [0, 24, 32, 17, 5] -> oldest->newest: [5, 17, 32, 24, 0]
    val toAppend =
      WheelRepository.computeNewSpinsToAppend(
        newestFirstPocketIds = listOf(0, 24, 32, 17, 5),
        existingOldestFirst = listOf(5, 17, 32),
      )
    assertEquals(listOf(24, 0), toAppend)

    // Partial overlap [32, 17] tail -> [24, 32, 17]
    val partial =
      WheelRepository.computeNewSpinsToAppend(
        newestFirstPocketIds = listOf(24, 32, 17),
        existingOldestFirst = listOf(5, 17, 32),
      )
    assertEquals(listOf(24), partial)
  }

  @Test
  fun `pocket label parser handles zero, double zero, and invalid strings`() {
    assertEquals(0, GeminiPredictorRepository.parsePocketLabel("0", WheelType.EUROPEAN))
    assertEquals(0, GeminiPredictorRepository.parsePocketLabel("00", WheelType.EUROPEAN))
    assertEquals(
      WheelGeometry.DOUBLE_ZERO_ID,
      GeminiPredictorRepository.parsePocketLabel("00", WheelType.AMERICAN),
    )
    assertEquals(36, GeminiPredictorRepository.parsePocketLabel(" 36 ", WheelType.EUROPEAN))
    assertNull(GeminiPredictorRepository.parsePocketLabel("37", WheelType.EUROPEAN))
    assertNull(GeminiPredictorRepository.parsePocketLabel("abc", WheelType.EUROPEAN))
  }

  @Test
  fun `self ui marker detector and status bar exclusion filter non-table numbers`() {
    assertEquals(true, NumberOcrParser.looksLikeSelfUi("WheelPulse Table 1 NEXT NUMBER"))
    assertEquals(true, NumberOcrParser.looksLikeSelfUi("Astra AI · 44 spins Significant Bias"))
    assertEquals(false, NumberOcrParser.looksLikeSelfUi("Winning Number 17 Red"))

    val elements =
      listOf(
        OcrTextElement("27", 900f, 12f, 950f, 40f), // system status bar battery % region
        OcrTextElement("19", 400f, 220f, 450f, 280f), // real table number
      )
    val filtered =
      NumberOcrParser.parseElements(
        elements = elements,
        allowDoubleZero = false,
        minTopY = 80f,
      )
    assertEquals(listOf(19), filtered.map { it.pocketId })
  }

  @Test
  fun `table tilt estimator calibrates flat with few spins and detects drop-zone tilt`() {
    val idleEstimate = TableTiltEstimator.inferFromWheelDistribution(snapshot = null)
    assertEquals(0.0, idleEstimate.tiltDeg, 0.001)
    assertTrue(idleEstimate.summary.contains("Flat", ignoreCase = true))

    // European sector clustered tightly around 0 / 32 / 15 / 26 / 3
    val biasedPockets = listOf(0, 32, 15, 26, 3, 0, 32, 15, 19, 26, 0, 32, 15, 4, 21, 0, 32, 15, 26, 35)
    val observations =
      biasedPockets.mapIndexed { idx, id ->
        SpinObservation(
          id = idx.toLong() + 1L,
          pocketId = id,
          direction = SpinDirection.CW,
          timestampMs = 1_000_000L + idx * 10_000L,
        )
      }
    val snapshot =
      RoulettePredictorEngine.analyze(
        wheelType = WheelType.EUROPEAN,
        spins = observations,
        activeDirection = SpinDirection.CW,
      )

    val tiltedEstimate = TableTiltEstimator.inferFromWheelDistribution(snapshot = snapshot)
    assertTrue("Expected table tilt > 0.35 deg, got ${tiltedEstimate.tiltDeg}", tiltedEstimate.tiltDeg > 0.35)
    assertTrue("Expected target arc in summary, got ${tiltedEstimate.summary}", tiltedEstimate.summary.contains("#"))
  }
}
