package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.unit.dp
import com.example.engine.OffsetBin
import com.example.engine.SectorStat
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.OutlineBright

@Composable
fun SectorProbabilityChart(
  sectors: List<SectorStat>,
  pocketCount: Int,
  modifier: Modifier = Modifier,
) {
  val uniformExpectedShare = if (sectors.isNotEmpty()) 1.0 / sectors.size else 1.0 / 6.0
  val maxShare =
    (sectors.maxOfOrNull { maxOf(it.observedShare, it.ensembleProb) } ?: 0.25)
      .coerceAtLeast(uniformExpectedShare * 1.6)

  Column(modifier = modifier.fillMaxWidth()) {
    Canvas(modifier = Modifier.fillMaxWidth().height(150.dp).padding(vertical = 8.dp)) {
      val barGroupCount = sectors.size.coerceAtLeast(1)
      val groupWidth = size.width / barGroupCount
      val barWidth = (groupWidth * 0.30f).coerceAtLeast(8.dp.toPx())
      val gap = 4.dp.toPx()

      // Uniform baseline dashed line
      val baselineY = size.height * (1f - (uniformExpectedShare / maxShare).toFloat())
      drawLine(
        color = OutlineBright,
        start = Offset(0f, baselineY),
        end = Offset(size.width, baselineY),
        strokeWidth = 1.5.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
      )

      sectors.forEachIndexed { idx, s ->
        val centerX = idx * groupWidth + groupWidth / 2f
        val obsHeight = ((s.observedShare / maxShare) * size.height).toFloat().coerceAtLeast(3.dp.toPx())
        val predHeight = ((s.ensembleProb / maxShare) * size.height).toFloat().coerceAtLeast(3.dp.toPx())

        // Observed bar
        drawRoundRect(
          color = CyanTelemetry.copy(alpha = 0.78f),
          topLeft = Offset(centerX - barWidth - gap / 2f, size.height - obsHeight),
          size = Size(barWidth, obsHeight),
          cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )

        // ML Ensemble bar
        val predColor =
          if (s.zScore >= 1.65) ChampagneGold else EmeraldPrimary
        drawRoundRect(
          color = predColor,
          topLeft = Offset(centerX + gap / 2f, size.height - predHeight),
          size = Size(barWidth, predHeight),
          cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )
      }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      sectors.forEach { s ->
        Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
          Text(
            text = "S${s.sectorIndex + 1}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = String.format("%.1f%%", s.ensembleProb * 100.0),
            style = MaterialTheme.typography.labelSmall,
            color =
              if (s.zScore >= 1.65) ChampagneGold else MaterialTheme.colorScheme.primary,
          )
        }
      }
    }

    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      LegendDot(color = CyanTelemetry, label = "Observed")
      LegendDot(color = EmeraldPrimary, label = "ML Posterior")
      LegendDot(color = ChampagneGold, label = "Hot Z ≥ 1.65")
    }
  }
}

@Composable
fun MarkovOffsetHistogram(
  bins: List<OffsetBin>,
  modifier: Modifier = Modifier,
) {
  val maxWeight = (bins.maxOfOrNull { it.weight } ?: 0.05).coerceAtLeast(0.04)
  val uniform = if (bins.isNotEmpty()) 1.0 / bins.size else 1.0 / 37.0

  Column(modifier = modifier.fillMaxWidth()) {
    Canvas(modifier = Modifier.fillMaxWidth().height(110.dp).padding(vertical = 6.dp)) {
      if (bins.isEmpty()) return@Canvas
      val barW = (size.width / bins.size) * 0.72f
      val step = size.width / bins.size

      val baseY = size.height * (1f - (uniform / maxWeight).toFloat()).coerceIn(0f, 1f)
      drawLine(
        color = OutlineBright,
        start = Offset(0f, baseY),
        end = Offset(size.width, baseY),
        strokeWidth = 1.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
      )

      bins.forEachIndexed { idx, bin ->
        val h = ((bin.weight / maxWeight) * size.height).toFloat().coerceAtLeast(2.dp.toPx())
        val isPeak = bin.weight > uniform * 1.35
        drawRoundRect(
          color = if (isPeak) ChampagneGold else EmeraldPrimary.copy(alpha = 0.65f),
          topLeft = Offset(idx * step + (step - barW) / 2f, size.height - h),
          size = Size(barW, h),
          cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
        )
      }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Text(
        text = "Δ +0",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = "Δ +${bins.size / 2}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = "Δ +${bins.size - 1}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun LegendDot(color: Color, label: String) {
  Row(
    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Canvas(modifier = Modifier.height(8.dp).padding(end = 2.dp)) {
      drawCircle(color = color, radius = 4.dp.toPx(), center = Offset(4.dp.toPx(), 4.dp.toPx()))
    }
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}
