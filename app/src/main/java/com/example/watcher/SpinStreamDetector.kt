package com.example.watcher

/**
 * Stateful temporal filter that converts frame-by-frame OCR pocket detections into clean,
 * deduplicated spin outcomes.
 *
 * Supports:
 * - [WatcherDetectionMode.AUTO_HYBRID]: watches BOTH the history strip (including back-to-back
 *   repeats) AND large winning-number popups simultaneously.
 * - [WatcherDetectionMode.RESULT_POPUP]: logs large winning numbers when they stabilize on screen.
 * - [WatcherDetectionMode.HISTORY_STRIP]: tracks a row of recent pockets and catches shifts.
 */
class SpinStreamDetector(
  private val requiredStabilityFrames: Int = 2,
  private val absenceClearFrames: Int = 3,
) {
  // RESULT_POPUP state
  private var popupPendingPocketId: Int? = null
  private var popupPendingStreak: Int = 0
  private var popupActiveDisplayedId: Int? = null
  private var popupAbsentCount: Int = 0

  // HISTORY_STRIP state
  private var stripPendingSeq: List<Int>? = null
  private var stripPendingStreak: Int = 0
  private var stripLastCommittedSeq: List<Int>? = null

  fun reset() {
    popupPendingPocketId = null
    popupPendingStreak = 0
    popupActiveDisplayedId = null
    popupAbsentCount = 0
    stripPendingSeq = null
    stripPendingStreak = 0
    stripLastCommittedSeq = null
  }

  /**
   * Returns the latest confirmed single spin ID (if a brand-new spin just arrived).
   * For initial bulk history import, inspect [stripLastCommittedSeq] via [extractInitialStrip].
   */
  fun onFrame(tokens: List<ParsedPocketToken>, mode: WatcherDetectionMode): Int? =
    when (mode) {
      WatcherDetectionMode.RESULT_POPUP -> processPopupFrame(tokens)
      WatcherDetectionMode.HISTORY_STRIP -> processHistoryStripFrame(tokens)
      WatcherDetectionMode.AUTO_HYBRID -> {
        val stripHit = processHistoryStripFrame(tokens)
        if (stripHit != null) {
          stripHit
        } else {
          // Only fall back to popup detection when a clearly prominent single badge dominates
          val prominent = pickProminentPopupToken(tokens)
          if (prominent != null) processPopupFrame(listOf(prominent)) else null
        }
      }
    }

  /**
   * Returns the current stabilized strip sequence (newest-first) for initial history import
   * when the watcher first sees a roulette board.
   */
  fun stabilizedHistoryStrip(): List<Int>? = stripLastCommittedSeq

  private fun pickProminentPopupToken(tokens: List<ParsedPocketToken>): ParsedPocketToken? {
    if (tokens.isEmpty()) return null
    val largest = tokens.maxByOrNull { it.height } ?: return null
    if (tokens.size == 1) return largest
    val sortedHeights = tokens.map { it.height }.sortedDescending()
    val second = sortedHeights.getOrNull(1) ?: 0f
    // Winning popup banner is noticeably taller than surrounding history strip chips
    return if (largest.height >= second * 1.45f) largest else null
  }

  private fun processPopupFrame(tokens: List<ParsedPocketToken>): Int? {
    if (tokens.isEmpty()) {
      popupPendingPocketId = null
      popupPendingStreak = 0
      if (popupActiveDisplayedId != null) {
        popupAbsentCount++
        if (popupAbsentCount >= absenceClearFrames) {
          popupActiveDisplayedId = null
          popupAbsentCount = 0
        }
      }
      return null
    }

    popupAbsentCount = 0
    val primary = tokens.maxByOrNull { it.height } ?: return null
    val candidate = primary.pocketId

    if (candidate == popupPendingPocketId) {
      popupPendingStreak++
    } else {
      popupPendingPocketId = candidate
      popupPendingStreak = 1
    }

    if (popupPendingStreak >= requiredStabilityFrames && candidate != popupActiveDisplayedId) {
      popupActiveDisplayedId = candidate
      return candidate
    }

    return null
  }

  private fun processHistoryStripFrame(tokens: List<ParsedPocketToken>): Int? {
    if (tokens.size < 2) {
      stripPendingSeq = null
      stripPendingStreak = 0
      return null
    }

    val extracted = NumberOcrParser.extractHistorySequence(tokens)
    val ordered =
      extracted.tokens
        .map { it.pocketId }
        .take(if (extracted.isStatsGrid) 500 else 14)
    if (ordered.size < 2) {
      stripPendingSeq = null
      stripPendingStreak = 0
      return null
    }

    if (ordered == stripPendingSeq) {
      stripPendingStreak++
    } else {
      stripPendingSeq = ordered
      stripPendingStreak = 1
    }

    if (stripPendingStreak < requiredStabilityFrames) {
      return null
    }

    val prev = stripLastCommittedSeq
    if (prev == null) {
      // Establish baseline strip without duplicating individual shifts
      stripLastCommittedSeq = ordered
      return null
    }

    if (ordered == prev) {
      return null
    }

    val detected = detectShiftNewNumber(prev, ordered)
    stripLastCommittedSeq = ordered
    return detected
  }

  private fun detectShiftNewNumber(prev: List<Int>, curr: List<Int>): Int? {
    if (curr.size >= 2 && prev.size >= 2) {
      // Case 1: Newest number prepended on the left: curr = [NEW, p0, p1, ...]
      val overlapLeft = minOf(curr.size - 1, prev.size)
      if (overlapLeft >= 2 && curr.subList(1, 1 + overlapLeft) == prev.subList(0, overlapLeft)) {
        return curr.first()
      }

      // Case 2: Newest number appended on the right: curr = [..., p_{n-2}, p_{n-1}, NEW]
      val overlapRight = minOf(curr.size - 1, prev.size)
      if (
        overlapRight >= 2 &&
          curr.subList(curr.size - 1 - overlapRight, curr.size - 1) ==
            prev.subList(prev.size - overlapRight, prev.size)
      ) {
        return curr.last()
      }
    }

    // Case 3: Different first item and overlapping tail of at least 1 element for 2-item strips
    if (curr.size >= 2 && prev.size >= 2 && curr[1] == prev[0] && curr[0] != prev[0]) {
      return curr[0]
    }

    return null
  }
}
