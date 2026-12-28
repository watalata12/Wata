package com.example.watcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.example.MainActivity
import com.example.ai.AiForecastState
import com.example.engine.PocketColor
import com.example.engine.PocketInfo
import com.example.engine.PredictionSnapshot
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import kotlin.math.abs

/**
 * Always-on-top, non-focusable floating pre-spin prediction HUD shown ONLY over external apps.
 * Displays ONE single pre-spin target number, exact ball speed (RPM & decel), bounce count,
 * and inferred roulette table tilt (never phone tilt).
 */
class FloatingHudManager(
  private val context: Context,
  private val onAiScanScreen: () -> Unit,
  private val onTogglePause: () -> Unit,
  private val onUndoLast: () -> Unit,
  private val onStopWatcher: () -> Unit,
) {
  private val windowManager = context.getSystemService(WindowManager::class.java)
  private var rootView: LinearLayout? = null
  private var layoutParams: WindowManager.LayoutParams? = null
  private var isCollapsed = false

  private lateinit var statusView: TextView
  private lateinit var lastCaughtView: TextView
  private lateinit var expandedContainer: LinearLayout
  private lateinit var nextCallBadgeHolder: LinearLayout
  private lateinit var nextCallTitleView: TextView
  private lateinit var physicsLineView: TextView
  private lateinit var tableTiltLineView: TextView
  private lateinit var aiReasonView: TextView
  private lateinit var aiScanBtn: TextView
  private lateinit var pauseBtn: TextView
  private lateinit var collapseBtn: TextView

  private var latestSnapshot: PredictionSnapshot? = null
  private var latestAiState: AiForecastState = AiForecastState.Idle
  private var latestPhysics: PhysicsTelemetrySnapshot = PhysicsTelemetrySnapshot()
  private var latestState: WatcherRuntimeState = WatcherRuntimeState()

  fun show() {
    if (!Settings.canDrawOverlays(context)) return
    if (rootView != null) return

    val params =
      WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
          @Suppress("DEPRECATION")
          WindowManager.LayoutParams.TYPE_PHONE
        },
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(12)
        val screenH = context.resources.displayMetrics.heightPixels
        y = (screenH * 0.66f).toInt().coerceAtLeast(dp(120))
      }

    val container = buildHudView(params)
    runCatching {
      windowManager.addView(container, params)
      rootView = container
      layoutParams = params
      updateHudExclusionRect()
      render()
    }
  }

  fun hide() {
    ScreenWatcherBus.hudExclusionRect = null
    val view = rootView ?: return
    rootView = null
    layoutParams = null
    runCatching { windowManager.removeView(view) }
  }

  fun update(
    state: WatcherRuntimeState,
    snapshot: PredictionSnapshot?,
    aiState: AiForecastState = latestAiState,
    physics: PhysicsTelemetrySnapshot = latestPhysics,
  ) {
    latestState = state
    if (snapshot != null) {
      latestSnapshot = snapshot
    }
    latestAiState = aiState
    latestPhysics = physics
    if (rootView != null) {
      render()
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun buildHudView(params: WindowManager.LayoutParams): LinearLayout {
    val maxWidthPx = (context.resources.displayMetrics.widthPixels * 0.88f).toInt().coerceAtLeast(dp(264))

    val card =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        minimumWidth = dp(256)
        background =
          GradientDrawable().apply {
            setColor(Color.parseColor("#F20B1211"))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.parseColor("#FF22C55E"))
          }
        elevation = dp(8).toFloat()
      }

    val headerRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }

    statusView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FF22C55E"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        maxLines = 1
        text = "● LIVE"
      }

    lastCaughtView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FFEAB308"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(8), 0, dp(8), 0)
        text = "Watching spin…"
      }

    collapseBtn =
      makeActionPill("–", "#FF1E2D2A", "#FFE6F1EE", compact = true) {
        isCollapsed = !isCollapsed
        render()
      }

    val openAppBtn =
      makeActionPill("↗", "#FF1E2D2A", "#FF22C55E", compact = true) {
        val intent =
          Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
          }
        context.startActivity(intent)
      }

    headerRow.addView(statusView)
    headerRow.addView(lastCaughtView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    headerRow.addView(openAppBtn)
    headerRow.addView(SpacerView(dp(4)))
    headerRow.addView(collapseBtn)

    var startX = 0
    var startY = 0
    var touchX = 0f
    var touchY = 0f
    var dragged = false
    headerRow.setOnTouchListener { _, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          startX = params.x
          startY = params.y
          touchX = event.rawX
          touchY = event.rawY
          dragged = false
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = (event.rawX - touchX).toInt()
          val dy = (event.rawY - touchY).toInt()
          if (abs(dx) > 6 || abs(dy) > 6) dragged = true
          params.x = startX + dx
          params.y = startY + dy
          runCatching { windowManager.updateViewLayout(card, params) }
          updateHudExclusionRect()
          true
        }
        MotionEvent.ACTION_UP -> {
          updateHudExclusionRect()
          !dragged
        }
        else -> false
      }
    }

    card.addView(headerRow)

    expandedContainer =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(8), 0, 0)
      }

    val heroRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background =
          GradientDrawable().apply {
            setColor(Color.parseColor("#FF12211E"))
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.parseColor("#FFEAB308"))
          }
      }

    nextCallBadgeHolder =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
      }

    val heroTextCol =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), 0, 0, 0)
      }

    nextCallTitleView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FFEAB308"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        text = "PRE-SPIN CALL"
      }

    physicsLineView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FF9CB2AD"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(2), 0, 0)
        text = "0.0 RPM · 0 bounces"
      }

    tableTiltLineView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FF4ADE80"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(1), 0, 0)
        text = "Table Tilt: Flat"
      }

    heroTextCol.addView(nextCallTitleView)
    heroTextCol.addView(physicsLineView)
    heroTextCol.addView(tableTiltLineView)

    heroRow.addView(nextCallBadgeHolder)
    heroRow.addView(heroTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    expandedContainer.addView(heroRow)

    aiReasonView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FFE6F1EE"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(6), 0, dp(8))
        layoutParams = LinearLayout.LayoutParams(maxWidthPx - dp(24), LinearLayout.LayoutParams.WRAP_CONTENT)
      }
    expandedContainer.addView(aiReasonView)

    val actionsRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }

    aiScanBtn = makeActionPill("Read Hits", "#FF14532D", "#FF4ADE80") { onAiScanScreen() }
    val undoBtn = makeActionPill("Undo", "#FF1E2D2A", "#FFE6F1EE") { onUndoLast() }
    pauseBtn = makeActionPill("Pause", "#FF1E2D2A", "#FFEAB308") { onTogglePause() }
    val stopBtn = makeActionPill("Stop", "#FF3B1219", "#FFF87171") { onStopWatcher() }

    actionsRow.addView(aiScanBtn)
    actionsRow.addView(SpacerView(dp(5)))
    actionsRow.addView(undoBtn)
    actionsRow.addView(SpacerView(dp(5)))
    actionsRow.addView(pauseBtn)
    actionsRow.addView(SpacerView(dp(5)))
    actionsRow.addView(stopBtn)

    expandedContainer.addView(actionsRow)
    card.addView(expandedContainer)

    return card
  }

  private fun render() {
    val state = latestState
    val snap = latestSnapshot
    val ai = latestAiState
    val phy = latestPhysics

    if (state.isPaused) {
      statusView.text = "⏸ PAUSED"
      statusView.setTextColor(Color.parseColor("#FFEAB308"))
    } else if (phy.isSpinInMotion) {
      statusView.text = "🔒 FROZEN"
      statusView.setTextColor(Color.parseColor("#FF4ADE80"))
    } else {
      statusView.text = "● LOCKED"
      statusView.setTextColor(Color.parseColor("#FF22C55E"))
    }

    val caught = state.lastCaughtSpin
    val totalSpins = snap?.totalSpins ?: 0
    lastCaughtView.text =
      when {
        caught != null -> "Last ${caught.displayLabel} · $totalSpins hits"
        totalSpins > 0 -> "$totalSpins hits logged"
        state.framesCaptured == 0 -> "Waiting frame…"
        state.recentRecognizedLabels.isNotEmpty() -> "Seen ${state.recentRecognizedLabels.take(4).joinToString(",")}"
        else -> "0 hits (f=${state.framesCaptured})"
      }

    collapseBtn.text = if (isCollapsed) "+" else "–"
    expandedContainer.visibility = if (isCollapsed) View.GONE else View.VISIBLE
    pauseBtn.text = if (state.isPaused) "Resume" else "Pause"
    aiScanBtn.text = if (ai is AiForecastState.Loading) "Reading…" else "Read Hits"

    val wheelType = snap?.wheelType ?: WheelType.EUROPEAN
    val muDeg = snap?.wheelCircularStats?.meanAngleDeg ?: 0.0
    val stepPkts = snap?.dominantStepOffsetPockets ?: 0
    val stepDeg = snap?.dominantStepAngleDeg ?: 0.0
    physicsLineView.text =
      String.format("Angle μ=%.0f° · Step Δ=%d pkts (%.0f°)", muDeg, stepPkts, stepDeg)
    tableTiltLineView.text = "Table: ${phy.tableTiltSummary}"

    // STRICT PRE-SPIN LOCK: never jump target mid-spin!
    val targetId =
      when {
        ai is AiForecastState.Ready -> ai.forecast.primaryPocketId
        else -> snap?.topPockets?.firstOrNull()?.pocket?.pocketId ?: snap?.recommendedCenter?.pocketId ?: 0
      }
    val targetPocket = WheelGeometry.pocketById(wheelType, targetId)
    val topEntry = snap?.pocketPredictionsByIndex?.firstOrNull { it.pocket.pocketId == targetId }
    val probPct = (topEntry?.ensembleProb ?: (1.0 / wheelType.pocketCount)) * 100.0
    val lift = topEntry?.liftOverUniform ?: 1.0
    nextCallBadgeHolder.removeAllViews()
    nextCallBadgeHolder.addView(createSingleNumberBadge(targetPocket))

    val ocrDiagLine =
      when {
        state.recentRecognizedLabels.isNotEmpty() ->
          "OCR: ${state.recentRecognizedLabels.take(8).joinToString(" · ")}"
        state.framesCaptured == 0 ->
          "No screen frames yet — pick Entire Screen when sharing."
        state.lastOcrRawSnippet.isNotBlank() ->
          "OCR saw: \"${state.lastOcrRawSnippet.take(36)}\""
        else ->
          "Scanning (${state.framesCaptured}f) — no numbers visible yet."
      }

    when (ai) {
      is AiForecastState.Ready -> {
        val labelPrefix = if (phy.isSpinInMotion) "FROZEN MID-SPIN" else "PRE-SPIN LOCK"
        nextCallTitleView.text = String.format("%s: #%s (%.1f%% · %.2f×)", labelPrefix, targetPocket.displayLabel, probPct, lift)
        aiReasonView.text = if (totalSpins == 0) ocrDiagLine else ai.forecast.reason
      }
      is AiForecastState.Loading -> {
        nextCallTitleView.text = "READING BOARD HITS…"
        aiReasonView.text = "3-pass OCR scanning past numbers & repeats…"
      }
      is AiForecastState.Error -> {
        nextCallTitleView.text = "PRE-SPIN: #${targetPocket.displayLabel}"
        aiReasonView.text = ai.message
      }
      is AiForecastState.Idle -> {
        nextCallTitleView.text = "PRE-SPIN: #${targetPocket.displayLabel}"
        aiReasonView.text = ocrDiagLine
      }
    }

    rootView?.post { updateHudExclusionRect() }
  }

  private fun createSingleNumberBadge(pocket: PocketInfo): TextView {
    val bgHex =
      when (pocket.color) {
        PocketColor.GREEN -> "#FF16A34A"
        PocketColor.RED -> "#FFDC2626"
        PocketColor.BLACK -> "#FF18181B"
      }
    return TextView(context).apply {
      text = pocket.displayLabel
      gravity = Gravity.CENTER
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
      setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
      layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
      background =
        GradientDrawable().apply {
          shape = GradientDrawable.OVAL
          setColor(Color.parseColor(bgHex))
          setStroke(dp(2), Color.parseColor("#FFEAB308"))
        }
    }
  }

  private fun makeActionPill(
    label: String,
    bgHex: String,
    fgHex: String,
    compact: Boolean = false,
    onClick: () -> Unit,
  ): TextView =
    TextView(context).apply {
      text = label
      gravity = Gravity.CENTER
      maxLines = 1
      setTextColor(Color.parseColor(fgHex))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
      minHeight = dp(if (compact) 40 else 44)
      minWidth = dp(if (compact) 40 else 48)
      setPadding(dp(10), dp(8), dp(10), dp(8))
      background =
        GradientDrawable().apply {
          setColor(Color.parseColor(bgHex))
          cornerRadius = dp(10).toFloat()
        }
      setOnClickListener { onClick() }
    }

  private fun updateHudExclusionRect() {
    val view = rootView ?: return
    val loc = IntArray(2)
    view.getLocationOnScreen(loc)
    val w = view.width
    val h = view.height
    if (w > 0 && h > 0) {
      ScreenWatcherBus.hudExclusionRect =
        RectF(
          (loc[0] - 2).toFloat(),
          (loc[1] - 2).toFloat(),
          (loc[0] + w + 2).toFloat(),
          (loc[1] + h + 2).toFloat(),
        )
    }
  }

  private fun SpacerView(widthPx: Int): View =
    View(context).apply { layoutParams = LinearLayout.LayoutParams(widthPx, 1) }

  private fun dp(value: Int): Int =
    (value * context.resources.displayMetrics.density).toInt()
}
