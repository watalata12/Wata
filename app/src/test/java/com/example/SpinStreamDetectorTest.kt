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
    assertEquals(true, NumberOcrParser.looksLikeSelfUi("Bias Diagnostics · Significant Bias"))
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

  @Test
  fun `ocr strip extractor, dual-pass merger, and batch parser handle repeats cleanly`() {
    val mixed =
      listOf(
        // Main history row around y=120
        ParsedPocketToken(17, "17", 40f, 105f, 30f, 55f, 120f),
        ParsedPocketToken(17, "17", 90f, 106f, 30f, 105f, 121f),
        ParsedPocketToken(0, "0", 140f, 104f, 30f, 155f, 119f),
        ParsedPocketToken(32, "32", 190f, 105f, 30f, 205f, 120f),
        // Stray UI badge at y=400
        ParsedPocketToken(5, "5", 300f, 380f, 40f, 320f, 400f),
      )
    val strip = NumberOcrParser.extractHistoryStrip(mixed)
    assertEquals(listOf(17, 17, 0, 32), strip.map { it.pocketId })

    val secondary =
      listOf(
        // Duplicate of 17 at x=56,y=121 (should dedupe)
        ParsedPocketToken(17, "17", 41f, 106f, 30f, 56f, 121f),
        // Extra badge missed by primary pass (should be kept)
        ParsedPocketToken(24, "24", 240f, 105f, 30f, 255f, 120f),
      )
    val merged = NumberOcrParser.mergeTokenPasses(strip, secondary)
    assertEquals(listOf(17, 17, 0, 32, 24), merged.map { it.pocketId })

    val batchEu = NumberOcrParser.parseBatchInput("17, 32 0, 00, 37, 5; 5", allowDoubleZero = false)
    assertEquals(listOf(17, 32, 0, 5, 5), batchEu)
    val batchUs = NumberOcrParser.parseBatchInput("17, 00, 5", allowDoubleZero = true)
    assertEquals(listOf(17, WheelGeometry.DOUBLE_ZERO_ID, 5), batchUs)

    // Wrapped punctuation around real winning numbers
    assertEquals(17, NumberOcrParser.parseSingleToken("#17", allowDoubleZero = false))
    assertEquals(0, NumberOcrParser.parseSingleToken("(0)", allowDoubleZero = false))
    assertEquals(32, NumberOcrParser.parseSingleToken("•32•", allowDoubleZero = false))
    assertNull(NumberOcrParser.parseSingleToken("$25", allowDoubleZero = false))
    assertNull(NumberOcrParser.parseSingleToken("35x", allowDoubleZero = false))
  }

  @Test
  fun `auto hybrid mode detects strip shift with repeat and pre-spin forecast uses exact pocket id`() {
    val detector = SpinStreamDetector(requiredStabilityFrames = 2)
    fun strip(vararg nums: Int): List<ParsedPocketToken> =
      nums.mapIndexed { idx, id ->
        ParsedPocketToken(id, id.toString(), 40f + idx * 50f, 60f, 30f, 55f + idx * 50f, 75f)
      }

    // Stabilize baseline [10, 23, 8]
    assertNull(detector.onFrame(strip(10, 23, 8), WatcherDetectionMode.AUTO_HYBRID))
    assertNull(detector.onFrame(strip(10, 23, 8), WatcherDetectionMode.AUTO_HYBRID))
    assertEquals(listOf(10, 23, 8), detector.stabilizedHistoryStrip())

    // Shift in new hit 10 (repeat) on left
    assertNull(detector.onFrame(strip(10, 10, 23, 8), WatcherDetectionMode.AUTO_HYBRID))
    assertEquals(10, detector.onFrame(strip(10, 10, 23, 8), WatcherDetectionMode.AUTO_HYBRID))

    val spins =
      listOf(0, 32, 15, 0, 32, 15, 26, 0, 32, 15, 0, 32).mapIndexed { idx, id ->
        SpinObservation(
          id = idx + 1L,
          pocketId = id,
          direction = SpinDirection.CW,
          timestampMs = 1_000_000L + idx * 5_000L,
        )
      }
    val snapshot = RoulettePredictorEngine.analyze(WheelType.EUROPEAN, spins, SpinDirection.CW)
    val forecast =
      GeminiPredictorRepository.computePreSpinMathForecast(
        snapshot = snapshot,
        recentSpins = spins,
        physics = com.example.watcher.PhysicsTelemetrySnapshot(),
      )
    assertEquals(snapshot.topPockets.first().pocket.pocketId, forecast.primaryPocketId)
    assertTrue(forecast.isPreSpinCall)
    assertTrue(forecast.isLockedForSpin)
  }

  @Test
  fun `extractHistorySequence reads full multi-row LAST 500 grid and ignores top bar and slider noise`() {
    // Modeled directly on the 888 Roulette Statistics -> LAST 500 screenshot (12 columns)
    val gridRows =
      listOf(
        listOf(2, 35, 36, 33, 3, 9, 33, 32, 24, 27, 29, 28),
        listOf(26, 21, 14, 24, 4, 26, 31, 12, 22, 25, 26, 6),
        listOf(30, 35, 26, 14, 7, 19, 34, 0, 17, 19, 22, 2),
        listOf(15, 5, 5, 6, 9, 9, 36, 11, 18, 33, 24, 26),
        listOf(8, 2, 35, 19, 10, 28, 2, 25, 34, 3, 19, 33),
        listOf(25, 25, 7, 32, 29, 26, 0, 7, 10, 0, 27, 23),
      )

    val tokens = mutableListOf<ParsedPocketToken>()
    // Duplicate thin live strip far above the Statistics modal header (y=190)
    listOf(2, 35, 36, 33, 3, 9, 33, 32, 24, 27, 29).forEachIndexed { col, id ->
      tokens.add(ParsedPocketToken(id, id.toString(), 20f + col * 85f, 170f, 36f, 45f + col * 85f, 188f))
    }
    // 12x6 LAST 500 grid inside modal (starting y=700, pitch=86px, height=40px)
    gridRows.forEachIndexed { r, row ->
      val cy = 700f + r * 86f
      row.forEachIndexed { col, id ->
        tokens.add(ParsedPocketToken(id, id.toString(), 30f + col * 85f, cy - 20f, 40f, 55f + col * 85f, cy))
      }
    }
    // Stray slider label "10" far below grid
    tokens.add(ParsedPocketToken(10, "10", 40f, 1520f, 42f, 65f, 1541f))

    val extracted =
      NumberOcrParser.extractHistorySequence(
        tokens = tokens,
        fullRecognizedText = "Statistics HOT/COLD ADVANCED LAST 500 RECENT ROUNDS 500",
      )

    assertTrue("Expected multi-row stats grid detection", extracted.isStatsGrid)
    assertEquals(6, extracted.gridRowCount)
    assertEquals(12, extracted.gridColumnCount)
    assertEquals(gridRows.flatten(), extracted.tokens.map { it.pocketId })
    assertTrue(NumberOcrParser.isStatisticsText("Statistics LAST 500"))
  }

  @Test
  fun `bidirectional history merge handles top strip expansion, scroll-down backfill, and faded anchors`() {
    val row1 = listOf(2, 35, 36, 33, 3, 9, 33, 32, 24, 27, 29, 28)
    val row2 = listOf(26, 21, 14, 24, 4, 26, 31, 12, 22, 25, 26, 6)
    val row3 = listOf(15, 5, 5, 6, 9, 9, 36, 11, 18, 33, 24, 26)
    val row4 = listOf(8, 2, 35, 19, 10, 28, 2, 25, 34, 3, 19, 33)
    val row5 = listOf(25, 25, 7, 32, 29, 26, 0, 7, 10, 0, 27, 23)

    // Case 1: Live 11-item top strip already saved -> user opens LAST 500 rows 1..3
    val initialTopStripOldest = listOf(2, 35, 36, 33, 3, 9, 33, 32, 24, 27, 29).reversed()
    val page1Newest = row1 + row2 + row3
    val expandMerge =
      WheelRepository.computeHistoryMerge(
        newestFirstPocketIds = page1Newest,
        existingOldestFirst = initialTopStripOldest,
        isStatsGrid = true,
      )
    assertEquals((listOf(28) + row2 + row3).reversed(), expandMerge.prependOldestFirst)
    assertTrue(expandMerge.appendOldestFirst.isEmpty())

    // Case 2: Re-scanning same page adds zero duplicates
    val page1Oldest = page1Newest.reversed()
    val dupMerge =
      WheelRepository.computeHistoryMerge(
        newestFirstPocketIds = page1Newest,
        existingOldestFirst = page1Oldest,
        isStatsGrid = true,
      )
    assertTrue(dupMerge.prependOldestFirst.isEmpty())
    assertTrue(dupMerge.appendOldestFirst.isEmpty())

    // Case 3: User scrolls DOWN -> row3 overlaps head of existing, rows 4..5 are older
    val page2Newest = row3 + row4 + row5
    val scrollMerge =
      WheelRepository.computeHistoryMerge(
        newestFirstPocketIds = page2Newest,
        existingOldestFirst = page1Oldest,
        isStatsGrid = true,
      )
    assertEquals((row4 + row5).reversed(), scrollMerge.prependOldestFirst)
    assertTrue(scrollMerge.appendOldestFirst.isEmpty())

    // Case 4: Fuzzy anchor when faded top row misses 2 numbers
    val fadedPage2Newest = row3.drop(2) + row4 + row5
    val fuzzyMerge =
      WheelRepository.computeHistoryMerge(
        newestFirstPocketIds = fadedPage2Newest,
        existingOldestFirst = page1Oldest,
        isStatsGrid = true,
      )
    assertEquals((row4 + row5).reversed(), fuzzyMerge.prependOldestFirst)
    assertTrue(fuzzyMerge.appendOldestFirst.isEmpty())

    // Verify full 60-spin combined history yields a real pre-spin forecast
    val combined = (scrollMerge.prependOldestFirst + page1Oldest).mapIndexed { idx, id ->
      SpinObservation(idx + 1L, id, SpinDirection.CW, timestampMs = 1_000_000L + idx * 1000L)
    }
    val snap = RoulettePredictorEngine.analyze(WheelType.EUROPEAN, combined, SpinDirection.CW)
    val forecast =
      GeminiPredictorRepository.computePreSpinMathForecast(
        snapshot = snap,
        recentSpins = combined,
        physics = com.example.watcher.PhysicsTelemetrySnapshot(isSpinInMotion = false),
      )
    assertEquals(60, snap.totalSpins)
    assertTrue(forecast.primaryPocketId in 0..36)
  }

  @Test
  fun `live strip flicker dropping one middle chip does not dump duplicate history`() {
    val existingOldest = listOf(24, 14, 21, 26, 28, 29, 27, 24, 32, 33, 9)
    // Simulated OCR frame missing middle chip 29
    val flickeredNewestFirst = listOf(9, 33, 32, 24, 27, 28, 26, 21, 14, 24)
    val merge =
      WheelRepository.computeHistoryMerge(
        newestFirstPocketIds = flickeredNewestFirst,
        existingOldestFirst = existingOldest,
        isStatsGrid = false,
      )
    assertTrue("Expected zero prepends on flicker", merge.prependOldestFirst.isEmpty())
    assertTrue("Expected zero duplicate appends on flicker", merge.appendOldestFirst.isEmpty())
  }
}
