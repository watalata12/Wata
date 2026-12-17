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
    setOf('$', '€', '£', '¥', '₹', '%', '°', '#', '.', ':', '/', 'x', 'X', '×', '+', '-')
  private val SEPARATORS = Regex("[\\s,|;\\[\\]()]+")
  private val SELF_APP_MARKERS =
    listOf(
      "wheelpulse",
      "next number",
      "watching screen",
      "astra ai",
      "ask gemini",
      "ask astra",
      "ai scan screen",
      "live reader",
      "significant bias",
      "bias diagnostics",
    )

  /**
   * Returns true when recognized screen text looks like WheelPulse's own UI so we never self-scan.
   */
  fun looksLikeSelfUi(fullRecognizedText: String): Boolean {
    if (fullRecognizedText.isBlank()) return false
    val lower = fullRecognizedText.lowercase()
    return SELF_APP_MARKERS.any { marker -> marker in lower }
  }

  /**
   * Extracts valid roulette pocket numbers (0..36, and 00 when [allowDoubleZero] is true)
   * from OCR elements, filtering out prices, multipliers, clocks, percentages, system status
   * bar entries, and elements inside the optional [exclusionRect] (Floating HUD).
   */
  fun parseElements(
    elements: List<OcrTextElement>,
    allowDoubleZero: Boolean,
    excludeLeft: Float? = null,
    excludeTop: Float? = null,
    excludeRight: Float? = null,
    excludeBottom: Float? = null,
    minTopY: Float = 0f,
  ): List<ParsedPocketToken> {
    val results = mutableListOf<ParsedPocketToken>()

    for (element in elements) {
      if (minTopY > 0f && element.centerY < minTopY) {
        continue
      }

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

  fun parseSingleToken(rawToken: String, allowDoubleZero: Boolean): Int? {
    val token = rawToken.trim().trimEnd(',', '.', '!', '?')
    if (token.isEmpty() || token.length > 2) return null

    if (token.any { it in DISALLOWED_ATTACHED_CHARS }) return null
    if (!token.all { it.isDigit() }) return null

    if (token == "00") {
      return if (allowDoubleZero) WheelGeometry.DOUBLE_ZERO_ID else null
    }

    // Reject padded tokens like "05"
    if (token.length == 2 && token.startsWith('0')) return null

    val value = token.toIntOrNull() ?: return null
    return if (value in 0..36) value else null
  }
}
