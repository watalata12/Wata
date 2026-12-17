package com.example.ui.components

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.engine.PocketColor
import com.example.engine.PredictionSnapshot
import com.example.ui.theme.BlackPocket
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CrimsonPocket
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GreenZeroPocket
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceHigh
import com.example.ui.theme.OutlineBright
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Composable
fun RouletteWheelCanvas(
  snapshot: PredictionSnapshot,
  selectedPocketId: Int?,
  lastSpunPocketId: Int?,
  onPocketTapped: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val pockets = snapshot.pocketPredictionsByIndex
  val n = pockets.size
  val stepDeg = 360f / n.toFloat()
  val recommendedIds = remember(snapshot.recommendedNeighbors) {
    snapshot.recommendedNeighbors.map { it.pocketId }.toSet()
  }
  val top1Id = snapshot.topPockets.firstOrNull()?.pocket?.pocketId
  val maxLift = remember(pockets) { pockets.maxOfOrNull { it.liftOverUniform }?.coerceAtLeast(1.2) ?: 1.5 }

  val targetCenterAngle =
    remember(snapshot.recommendedCenter) { snapshot.recommendedCenter.wheelIndex * stepDeg - 90f }
  val animatedReticleAngle by
    animateFloatAsState(
      targetValue = targetCenterAngle,
      animationSpec = spring(dampingRatio = 0.78f, stiffness = 260f),
      label = "reticle_angle",
    )

  val primaryColor = MaterialTheme.colorScheme.primary
  val goldColor = MaterialTheme.colorScheme.secondary
  val surfaceColor = MaterialTheme.colorScheme.surface
  val textColor = MaterialTheme.colorScheme.onSurface

  val numberPaint = remember {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      textAlign = Paint.Align.CENTER
      typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
  }
  val centerTitlePaint = remember {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      textAlign = Paint.Align.CENTER
      typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
  }
  val centerSubPaint = remember {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      textAlign = Paint.Align.CENTER
      typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    }
  }

  Box(
    modifier =
      modifier
        .fillMaxWidth()
        .aspectRatio(1f)
        .padding(4.dp)
        .testTag("roulette_wheel_canvas")
        .semantics {
          contentDescription =
            "Interactive roulette wheel probability heatmap. Top predicted pocket ${snapshot.recommendedCenter.displayLabel}."
        },
    contentAlignment = Alignment.Center,
  ) {
    Canvas(
      modifier =
        Modifier.fillMaxSize().pointerInput(n, pockets) {
          detectTapGestures { offset ->
            val cx = size.width / 2f
            val cy = size.height / 2f
            val dx = offset.x - cx
            val dy = offset.y - cy
            val dist = hypot(dx, dy)
            val maxR = minOf(size.width, size.height) / 2f
            if (dist in (maxR * 0.30f)..(maxR * 0.98f)) {
              var deg = (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat() + 90f
              if (deg < 0f) deg += 360f
              val shifted = (deg + stepDeg / 2f) % 360f
              val idx = (shifted / stepDeg).toInt().coerceIn(0, n - 1)
              onPocketTapped(pockets[idx].pocket.pocketId)
            }
          }
        }
    ) {
      val radius = minOf(size.width, size.height) / 2f
      val center = Offset(size.width / 2f, size.height / 2f)

      // 1. Subtle radial ambient glow
      drawCircle(
        brush =
          Brush.radialGradient(
            colors = listOf(EmeraldPrimary.copy(alpha = 0.14f), Color.Transparent),
            center = center,
            radius = radius,
          ),
        radius = radius,
        center = center,
      )

      val heatOuterMax = radius * 0.98f
      val pocketOuterR = radius * 0.84f
      val pocketInnerR = radius * 0.56f
      val pocketMidR = (pocketOuterR + pocketInnerR) * 0.5f
      val pocketStrokeW = pocketOuterR - pocketInnerR

      // 2. Outer Probability Heatmap Bars + Pockets
      for (i in 0 until n) {
        val pred = pockets[i]
        val startAngle = i * stepDeg - 90f - stepDeg / 2f
        val midAngleRad = ((i * stepDeg - 90f) * PI / 180.0)

        // Normalized lift intensity
        val normLift = ((pred.liftOverUniform - 0.6) / (maxLift - 0.6)).coerceIn(0.05, 1.0).toFloat()
        val barEndR = pocketOuterR + (heatOuterMax - pocketOuterR) * normLift
        val pStart =
          Offset(
            center.x + (pocketOuterR + 3.dp.toPx()) * cos(midAngleRad).toFloat(),
            center.y + (pocketOuterR + 3.dp.toPx()) * sin(midAngleRad).toFloat(),
          )
        val pEnd =
          Offset(
            center.x + barEndR * cos(midAngleRad).toFloat(),
            center.y + barEndR * sin(midAngleRad).toFloat(),
          )
        val isRecommended = pred.pocket.pocketId in recommendedIds
        val heatColor =
          when {
            pred.pocket.pocketId == top1Id -> ChampagneGold
            isRecommended -> EmeraldPrimary
            normLift > 0.65f -> EmeraldPrimary.copy(alpha = 0.78f)
            else -> OutlineBright.copy(alpha = 0.55f)
          }
        drawLine(
          color = heatColor,
          start = pStart,
          end = pEnd,
          strokeWidth = if (isRecommended) 5.5.dp.toPx() else 3.2.dp.toPx(),
          cap = StrokeCap.Round,
        )

        // Pocket segment
        val basePocketColor =
          when (pred.pocket.color) {
            PocketColor.GREEN -> GreenZeroPocket
            PocketColor.RED -> CrimsonPocket
            PocketColor.BLACK -> BlackPocket
          }

        drawArc(
          color = basePocketColor,
          startAngle = startAngle + 0.4f,
          sweepAngle = stepDeg - 0.8f,
          useCenter = false,
          topLeft = Offset(center.x - pocketMidR, center.y - pocketMidR),
          size = Size(pocketMidR * 2f, pocketMidR * 2f),
          style = Stroke(width = pocketStrokeW),
        )

        // Highlight ring for recommended sector / selected / last hit
        if (isRecommended) {
          drawArc(
            color = ChampagneGold.copy(alpha = 0.28f),
            startAngle = startAngle,
            sweepAngle = stepDeg,
            useCenter = false,
            topLeft = Offset(center.x - pocketMidR, center.y - pocketMidR),
            size = Size(pocketMidR * 2f, pocketMidR * 2f),
            style = Stroke(width = pocketStrokeW),
          )
        }

        if (pred.pocket.pocketId == selectedPocketId) {
          drawArc(
            color = Color.White,
            startAngle = startAngle,
            sweepAngle = stepDeg,
            useCenter = false,
            topLeft = Offset(center.x - pocketMidR, center.y - pocketMidR),
            size = Size(pocketMidR * 2f, pocketMidR * 2f),
            style = Stroke(width = 2.5.dp.toPx()),
          )
        }

        if (pred.pocket.pocketId == lastSpunPocketId) {
          val ballR = pocketInnerR - 7.dp.toPx()
          drawCircle(
            color = Color.White,
            radius = 4.5.dp.toPx(),
            center =
              Offset(
                center.x + ballR * cos(midAngleRad).toFloat(),
                center.y + ballR * sin(midAngleRad).toFloat(),
              ),
          )
        }

        // Pocket numeral
        val labelR = pocketMidR
        val lx = center.x + labelR * cos(midAngleRad).toFloat()
        val ly = center.y + labelR * sin(midAngleRad).toFloat()
        numberPaint.textSize = (radius * 0.068f).coerceIn(18f, 34f)
        numberPaint.color =
          if (pred.pocket.pocketId == top1Id) ChampagneGold.toArgb() else TextPrimary.toArgb()
        val metrics = numberPaint.fontMetrics
        val baselineOffset = -(metrics.ascent + metrics.descent) / 2f
        drawContext.canvas.nativeCanvas.drawText(
          pred.pocket.displayLabel,
          lx,
          ly + baselineOffset,
          numberPaint,
        )
      }

      // 3. Outer Gold Target Sector Arc around recommended 5-pocket cluster
      val arcRadius = pocketOuterR + 3.dp.toPx()
      val clusterSweep = stepDeg * 5f
      drawArc(
        color = goldColor,
        startAngle = animatedReticleAngle - clusterSweep / 2f,
        sweepAngle = clusterSweep,
        useCenter = false,
        topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
        size = Size(arcRadius * 2f, arcRadius * 2f),
        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
      )

      // 4. Inner bezel & turret hub
      drawCircle(
        color = ObsidianSurfaceHigh,
        radius = pocketInnerR - 2.dp.toPx(),
        center = center,
        style = Stroke(width = 2.dp.toPx()),
      )
      drawCircle(
        color = ObsidianBg,
        radius = pocketInnerR - 14.dp.toPx(),
        center = center,
      )
      drawCircle(
        color = surfaceColor,
        radius = pocketInnerR - 18.dp.toPx(),
        center = center,
      )
      drawCircle(
        color = primaryColor.copy(alpha = 0.45f),
        radius = pocketInnerR - 18.dp.toPx(),
        center = center,
        style = Stroke(width = 1.5.dp.toPx()),
      )

      // Reticle pointer from hub to target center
      val retRad = (animatedReticleAngle * PI / 180.0)
      drawLine(
        color = goldColor.copy(alpha = 0.7f),
        start =
          Offset(
            center.x + (pocketInnerR - 18.dp.toPx()) * cos(retRad).toFloat(),
            center.y + (pocketInnerR - 18.dp.toPx()) * sin(retRad).toFloat(),
          ),
        end =
          Offset(
            center.x + (pocketInnerR - 4.dp.toPx()) * cos(retRad).toFloat(),
            center.y + (pocketInnerR - 4.dp.toPx()) * sin(retRad).toFloat(),
          ),
        strokeWidth = 3.dp.toPx(),
        cap = StrokeCap.Round,
      )

      // 5. Hub Center Telemetry Text
      centerSubPaint.color = TextSecondary.toArgb()
      centerSubPaint.textSize = (radius * 0.064f).coerceIn(18f, 28f)
      drawContext.canvas.nativeCanvas.drawText(
        "TARGET ZONE",
        center.x,
        center.y - radius * 0.14f,
        centerSubPaint,
      )

      centerTitlePaint.color = goldColor.toArgb()
      centerTitlePaint.textSize = (radius * 0.22f).coerceIn(48f, 96f)
      drawContext.canvas.nativeCanvas.drawText(
        snapshot.recommendedCenter.displayLabel,
        center.x,
        center.y + radius * 0.06f,
        centerTitlePaint,
      )

      val pctText = String.format("%.1f%% (±2)", snapshot.neighborClusterProbability * 100.0)
      centerSubPaint.color = primaryColor.toArgb()
      centerSubPaint.textSize = (radius * 0.072f).coerceIn(20f, 32f)
      drawContext.canvas.nativeCanvas.drawText(
        pctText,
        center.x,
        center.y + radius * 0.18f,
        centerSubPaint,
      )

      centerSubPaint.color = textColor.copy(alpha = 0.65f).toArgb()
      centerSubPaint.textSize = (radius * 0.056f).coerceIn(16f, 24f)
      drawContext.canvas.nativeCanvas.drawText(
        "${snapshot.activeDirection.name} · ${snapshot.totalSpins} SPINS",
        center.x,
        center.y + radius * 0.27f,
        centerSubPaint,
      )
    }
  }
}
