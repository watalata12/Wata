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
 * Always-on-top, non-focusable floating prediction HUD over other apps.
 * Highlights the #1 NEXT SPIN CALL, 5-pocket bet zone, Gemini AI rationale,
 * and 1-tap AI Screen Scan / Undo / Pause / Stop buttons.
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
  private lateinit var nextCallRow: LinearLayout
  private lateinit var nextCallLabelView: TextView
  private lateinit var nextCallBadgeHolder: LinearLayout
  private lateinit var sectorBadgesRow: LinearLayout
  private lateinit var aiReasonView: TextView
  private lateinit var metricsView: TextView
  private lateinit var aiScanBtn: TextView
  private lateinit var pauseBtn: TextView
  private lateinit var collapseBtn: TextView

  private var latestSnapshot: PredictionSnapshot? = null
  private var latestAiState: AiForecastState = AiForecastState.Idle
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
        y = dp(84)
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
  ) {
    latestState = state
    if (snapshot != null) {
      latestSnapshot = snapshot
    }
    latestAiState = aiState
    if (rootView != null) {
      render()
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun buildHudView(params: WindowManager.LayoutParams): LinearLayout {
    val card =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background =
          GradientDrawable().apply {
            setColor(Color.parseColor("#F00B1211"))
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
        text = "● LIVE"
      }

    lastCaughtView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FFEAB308"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        setPadding(dp(8), 0, dp(8), 0)
        text = "Scanning…"
      }

    collapseBtn =
      makeActionPill("–", "#FF1E2D2A", "#FFE6F1EE") {
        isCollapsed = !isCollapsed
        render()
      }

    val openAppBtn =
      makeActionPill("↗", "#FF1E2D2A", "#FF22C55E") {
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

    // Hero NEXT CALL row
    nextCallRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(6), dp(8), dp(6))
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

    val nextCallTextCol =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), 0, 0, 0)
      }

    nextCallLabelView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FFEAB308"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        text = "NEXT CALL"
      }

    sectorBadgesRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(4), 0, 0)
      }

    nextCallTextCol.addView(nextCallLabelView)
    nextCallTextCol.addView(sectorBadgesRow)

    nextCallRow.addView(nextCallBadgeHolder)
    nextCallRow.addView(nextCallTextCol)
    expandedContainer.addView(nextCallRow)

    aiReasonView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FFE6F1EE"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        maxLines = 2
        setPadding(0, dp(6), 0, dp(2))
      }
    expandedContainer.addView(aiReasonView)

    metricsView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#FF9CB2AD"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        setPadding(0, 0, 0, dp(8))
      }
    expandedContainer.addView(metricsView)

    val actionsRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }

    aiScanBtn = makeActionPill("AI Scan", "#FF14532D", "#FF4ADE80") { onAiScanScreen() }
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

    if (state.isPaused) {
      statusView.text = "⏸ PAUSED"
      statusView.setTextColor(Color.parseColor("#FFEAB308"))
    } else {
      statusView.text = "● LIVE"
      statusView.setTextColor(Color.parseColor("#FF22C55E"))
    }

    val caught = state.lastCaughtSpin
    lastCaughtView.text =
      if (caught != null) "Last: ${caught.displayLabel} (#${state.autoCaughtCount})"
      else "Tap AI Scan or wait"

    collapseBtn.text = if (isCollapsed) "+" else "–"
    expandedContainer.visibility = if (isCollapsed) View.GONE else View.VISIBLE
    pauseBtn.text = if (state.isPaused) "Resume" else "Pause"
    aiScanBtn.text = if (ai is AiForecastState.Loading) "Reading…" else "AI Scan"

    val wheelType = snap?.wheelType ?: WheelType.EUROPEAN

    when (ai) {
      is AiForecastState.Ready -> {
        val f = ai.forecast
        val primaryPocket = WheelGeometry.pocketById(wheelType, f.primaryPocketId)
        nextCallBadgeHolder.removeAllViews()
        nextCallBadgeHolder.addView(createPocketBadge(primaryPocket, isCenter = true, sizeDp = 38))
        nextCallLabelView.text = "AI NEXT CALL · ${f.sectorCall} (${f.confidencePercent}%)"

        sectorBadgesRow.removeAllViews()
        f.backupPocketIds.take(4).forEachIndexed { idx, pid ->
          if (idx > 0) sectorBadgesRow.addView(SpacerView(dp(4)))
          val p = WheelGeometry.pocketById(wheelType, pid)
          sectorBadgesRow.addView(createPocketBadge(p, isCenter = false, sizeDp = 24))
        }
        aiReasonView.text = f.reason
        metricsView.text = "${f.outsideCall} · Spins: ${snap?.totalSpins ?: 0}"
      }
      is AiForecastState.Loading -> {
        renderMathFallback(snap, wheelType, reasonOverride = "Gemini AI analyzing screen & spin pattern…")
      }
      is AiForecastState.Error -> {
        renderMathFallback(snap, wheelType, reasonOverride = "AI: ${ai.message}")
      }
      is AiForecastState.Idle -> {
        renderMathFallback(snap, wheelType, reasonOverride = null)
      }
    }

    rootView?.post { updateHudExclusionRect() }
  }

  private fun renderMathFallback(
    snap: PredictionSnapshot?,
    wheelType: WheelType,
    reasonOverride: String?,
  ) {
    if (snap != null) {
      val center = snap.topPockets.firstOrNull()?.pocket ?: snap.recommendedCenter
      nextCallBadgeHolder.removeAllViews()
      nextCallBadgeHolder.addView(createPocketBadge(center, isCenter = true, sizeDp = 38))
      val sectorPct = String.format("%.1f%%", snap.neighborClusterProbability * 100.0)
      nextCallLabelView.text = "NEXT CALL · ${snap.recommendedCenter.displayLabel} ± 2 ($sectorPct)"

      sectorBadgesRow.removeAllViews()
      snap.recommendedNeighbors.filter { it.pocketId != center.pocketId }.take(4).forEachIndexed { idx, pocket ->
        if (idx > 0) sectorBadgesRow.addView(SpacerView(dp(4)))
        sectorBadgesRow.addView(createPocketBadge(pocket, isCenter = false, sizeDp = 24))
      }

      aiReasonView.text =
        reasonOverride ?: "Tap 'AI Scan' over any table to read history & predict."
      metricsView.text =
        "Spins: ${snap.totalSpins} · Conf: ${String.format("%.0f%%", snap.confidenceScore)} · ${snap.biasVerdict.title}"
    } else {
      nextCallBadgeHolder.removeAllViews()
      nextCallBadgeHolder.addView(
        createPocketBadge(WheelGeometry.pocketById(wheelType, 0), isCenter = true, sizeDp = 38)
      )
      nextCallLabelView.text = "NEXT CALL · READY"
      sectorBadgesRow.removeAllViews()
      aiReasonView.text = reasonOverride ?: "Open your roulette table & tap AI Scan."
      metricsView.text = "Auto OCR + Gemini Vision ready"
    }
  }

  private fun createPocketBadge(pocket: PocketInfo, isCenter: Boolean, sizeDp: Int): TextView {
    val bgHex =
      when (pocket.color) {
        PocketColor.GREEN -> "#FF16A34A"
        PocketColor.RED -> "#FFDC2626"
        PocketColor.BLACK -> "#FF18181B"
      }
    val borderHex = if (isCenter) "#FFEAB308" else "#FF334743"
    return TextView(context).apply {
      text = pocket.displayLabel
      gravity = Gravity.CENTER
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCenter) 15f else 11f)
      setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
      layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
      background =
        GradientDrawable().apply {
          shape = GradientDrawable.OVAL
          setColor(Color.parseColor(bgHex))
          setStroke(dp(if (isCenter) 2 else 1), Color.parseColor(borderHex))
        }
    }
  }

  private fun makeActionPill(
    label: String,
    bgHex: String,
    fgHex: String,
    onClick: () -> Unit,
  ): TextView =
    TextView(context).apply {
      text = label
      gravity = Gravity.CENTER
      setTextColor(Color.parseColor(fgHex))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
      minHeight = dp(36)
      minWidth = dp(40)
      setPadding(dp(9), dp(6), dp(9), dp(6))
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
          (loc[0] - 12).toFloat(),
          (loc[1] - 12).toFloat(),
          (loc[0] + w + 12).toFloat(),
          (loc[1] + h + 12).toFloat(),
        )
    }
  }

  private fun SpacerView(widthPx: Int): View =
    View(context).apply { layoutParams = LinearLayout.LayoutParams(widthPx, 1) }

  private fun dp(value: Int): Int =
    (value * context.resources.displayMetrics.density).toInt()
}
