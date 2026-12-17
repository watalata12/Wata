package com.example.watcher

/**
 * Stateful temporal filter that converts noisy frame-by-frame OCR pocket detections
 * into clean, deduplicated spin outcomes.
 *
 * - In [WatcherDetectionMode.RESULT_POPUP], picks the most prominent pocket number,
 *   requires 2 consecutive matching frames to eliminate spin-animation flicker,
 *   and suppresses duplicates until the number disappears for >= 3 frames or changes.
 * - In [WatcherDetectionMode.HISTORY_STRIP], reads a left-to-right row of recent pockets,
 *   stabilizes the sequence over 2 consecutive frames, and detects when a new spin
 *   shifts into the front (left) or back (right) of the strip—catching even back-to-back
 *   identical repeats.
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

  fun onFrame(tokens: List<ParsedPocketToken>, mode: WatcherDetectionMode): Int? =
    when (mode) {
      WatcherDetectionMode.RESULT_POPUP -> processPopupFrame(tokens)
      WatcherDetectionMode.HISTORY_STRIP -> processHistoryStripFrame(tokens)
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

    // Prefer the largest / tallest number on screen in the scan region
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

    // Order left-to-right (grouping rows roughly by 28px vertical bands)
    val ordered =
      tokens
        .sortedWith(compareBy<ParsedPocketToken>({ (it.centerY / 28f).toInt() }, { it.centerX }))
        .map { it.pocketId }
        .take(10)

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
      // Establish baseline strip without mass-logging historical numbers
      stripLastCommittedSeq = ordered
      return null
    }

    if (ordered == prev) {
      return null
    }

    // Detect single-item prepend on left (most roulette strips put newest on left)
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
