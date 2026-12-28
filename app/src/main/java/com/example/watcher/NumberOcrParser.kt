package com.example.watcher

import com.example.engine.WheelGeometry

data class OcrTextElement(
  val text: String,
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
) {
  val width: Float get() = (right - left).coerceAtLeast(1f)
  val height: Float get() = (bottom - top).coerceAtLeast(1f)
  val centerX: Float get() = (left + right) * 0.5f
  val centerY: Float get() = (top + bottom) * 0.5f
}

data class ParsedPocketToken(
  val pocketId: Int,
  val displayLabel: String,
  val left: Float,
  val top: Float,
  val height: Float,
  val centerX: Float,
  val centerY: Float,
)

object NumberOcrParser {

  private val DISALLOWED_ATTACHED_CHARS =
    setOf('$', '€', '£', '¥', '₹', '%', '.', ':', '/', 'x', 'X', '×', '+', '-')
  private val SEPARATORS = Regex("[\\s,|;\\[\\]()•·|{}\"'<>]+")
  private val SELF_APP_MARKERS =
    listOf(
      "wheelpulse",
      "astra 6.3",
      "bias diagnostics",
      "significant bias",
      "auto screen watcher",
      "floating prediction hud",
      "locked · before spin",
      "frozen mid-spin",
    )

  /**
   * Returns true only when recognized screen text unmistakably matches WheelPulse's own UI
   * so we never self-scan while avoiding false positives on real roulette tables.
   */
  fun looksLikeSelfUi(fullRecognizedText: String): Boolean {
    if (fullRecognizedText.isBlank()) return false
    val lower = fullRecognizedText.lowercase()
    if ("wheelpulse" in lower) return true
    var hits = 0
    for (marker in SELF_APP_MARKERS) {
      if (marker in lower) {
        hits++
        if (hits >= 2) return true
      }
    }
    return false
  }

  /**
   * Extracts valid roulette pocket numbers (0..36, and 00 when [allowDoubleZero] is true)
   * from OCR elements, filtering out prices, multipliers, clocks, percentages, system status
   * bar entries, and elements inside the optional Floating HUD exclusion rect.
   */
  fun parseElements(
    elements: List<OcrTextElement>,
    allowDoubleZero: Boolean,
    excludeLeft: Float? = null,
    excludeTop: Float? = null,
    excludeRight: Float? = null,
    excludeBottom: Float? = null,
    minTopY: Float = 0f,
    maxBottomY: Float = Float.MAX_VALUE,
  ): List<ParsedPocketToken> {
    val results = mutableListOf<ParsedPocketToken>()

    for (element in elements) {
      if (minTopY > 0f && element.centerY < minTopY) continue
      if (element.centerY > maxBottomY) continue

      if (
        excludeLeft != null &&
          excludeTop != null &&
          excludeRight != null &&
          excludeBottom != null &&
          element.centerX in excludeLeft..excludeRight &&
          element.centerY in excludeTop..excludeBottom
      ) {
        continue
      }

      val raw = element.text.trim()
      if (raw.isEmpty()) continue

      val subTokens = raw.split(SEPARATORS).filter { it.isNotEmpty() }
      val subCount = subTokens.size.coerceAtLeast(1)

      subTokens.forEachIndexed { idx, token ->
        val parsedId = parseSingleToken(token, allowDoubleZero) ?: return@forEachIndexed
        val label = if (parsedId == WheelGeometry.DOUBLE_ZERO_ID) "00" else parsedId.toString()
        val approxCenterX =
          if (subCount == 1) element.centerX
          else element.left + (element.width * (idx + 0.5f) / subCount.toFloat())
        results.add(
          ParsedPocketToken(
            pocketId = parsedId,
            displayLabel = label,
            left = element.left,
            top = element.top,
            height = element.height,
            centerX = approxCenterX,
            centerY = element.centerY,
          )
        )
      }
    }

    return results
  }

  /**
   * Orders detected tokens into the dominant horizontal history strip (newest-first, left-to-right).
   * Groups tokens by adaptive vertical row band so tiny badges and large banners both sort accurately.
   */
  fun extractHistoryStrip(tokens: List<ParsedPocketToken>): List<ParsedPocketToken> {
    if (tokens.isEmpty()) return emptyList()
    if (tokens.size == 1) return tokens

    val sortedByY = tokens.sortedBy { it.centerY }
    val rows = mutableListOf<MutableList<ParsedPocketToken>>()
    for (tok in sortedByY) {
      val targetRow = rows.lastOrNull()
      if (targetRow == null) {
        rows.add(mutableListOf(tok))
      } else {
        val avgY = targetRow.map { it.centerY }.average().toFloat()
        val avgH = targetRow.map { it.height }.average().toFloat().coerceAtLeast(16f)
        if (kotlin.math.abs(tok.centerY - avgY) <= avgH * 0.95f) {
          targetRow.add(tok)
        } else {
          rows.add(mutableListOf(tok))
        }
      }
    }

    // Pick the longest coherent row of roughly similar-height badges (the real history strip)
    val bestRow =
      rows
        .filter { it.size >= 2 }
        .maxWithOrNull(
          compareBy<List<ParsedPocketToken>>(
            { row -> row.size },
            { row ->
              // Prefer compact evenly-sized rows over random scattered text
              val hs = row.map { it.height }
              val spread = (hs.maxOrNull() ?: 1f) - (hs.minOrNull() ?: 1f)
              -spread
            },
          )
        )
        ?: return sortedByY

    return bestRow.sortedBy { it.centerX }
  }

  /**
   * Deduplicates tokens returned by dual-pass OCR (original + contrast-enhanced) when two boxes
   * refer to the same physical badge on screen.
   */
  fun mergeTokenPasses(
    primary: List<ParsedPocketToken>,
    secondary: List<ParsedPocketToken>,
  ): List<ParsedPocketToken> {
    if (secondary.isEmpty()) return primary
    if (primary.isEmpty()) return secondary
    val merged = primary.toMutableList()
    for (cand in secondary) {
      val tol = (cand.height * 0.65f).coerceAtLeast(16f)
      val duplicate = merged.any { existing ->
        kotlin.math.abs(existing.centerX - cand.centerX) <= tol &&
          kotlin.math.abs(existing.centerY - cand.centerY) <= tol
      }
      if (!duplicate) {
        merged.add(cand)
      }
    }
    return merged
  }

  /**
   * Parses a user-pasted comma/space-separated sequence of past spin numbers
   * (e.g. "17, 32, 0, 5, 24" or "17 32 00 5").
   */
  fun parseBatchInput(raw: String, allowDoubleZero: Boolean): List<Int> {
    if (raw.isBlank()) return emptyList()
    return raw
      .split(Regex("[\\s,;|/]+"))
      .mapNotNull { token -> parseSingleToken(token, allowDoubleZero) }
  }

  fun parseSingleToken(rawToken: String, allowDoubleZero: Boolean): Int? {
    val trimmed = rawToken.trim().trimStart('#', '•', '·', '(', '[', '{', '"', '\'').trimEnd(',', '.', '!', '?', '°', '•', '·', ')', ']', '}', '"', '\'')
    if (trimmed.isEmpty() || trimmed.length > 2) return null

    if (trimmed.any { it in DISALLOWED_ATTACHED_CHARS }) return null
    if (!trimmed.all { it.isDigit() }) return null

    if (trimmed == "00") {
      return if (allowDoubleZero) WheelGeometry.DOUBLE_ZERO_ID else null
    }

    // Reject zero-padded tokens like "05"
    if (trimmed.length == 2 && trimmed.startsWith('0')) return null

    val value = trimmed.toIntOrNull() ?: return null
    return if (value in 0..36) value else null
  }
}
