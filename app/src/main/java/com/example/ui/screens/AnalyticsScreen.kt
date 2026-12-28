package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.WheelUiState
import com.example.ui.components.MarkovOffsetHistogram
import com.example.ui.components.SectorProbabilityChart
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CrimsonPocket
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GreenZeroPocket

@Composable
fun AnalyticsScreen(
  uiState: WheelUiState,
  modifier: Modifier = Modifier,
) {
  val snapshot = uiState.prediction

  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
      modifier = Modifier.fillMaxSize().widthIn(max = 720.dp),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Column {
          Text(
            text = stringResource(R.string.analytics_title),
            style = MaterialTheme.typography.headlineMedium,
          )
          Text(
            text = "Ensemble decomposition across ${snapshot.totalSpins} spins · ${snapshot.wheelType.label}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      // 1. Adaptive ML Model Weights
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shape = MaterialTheme.shapes.medium,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = "Adaptive Ensemble Weights",
              style = MaterialTheme.typography.titleMedium,
            )
            WeightBarRow("Bayesian Spatial", snapshot.modelWeights.bayesianSpatial, EmeraldPrimary)
            WeightBarRow("Markov Circle Step", snapshot.modelWeights.markovSignature, ChampagneGold)
            WeightBarRow("Fourier Harmonics", snapshot.modelWeights.fourierHarmonic, Color(0xFFBB86FC))
            WeightBarRow("EWMA Recency", snapshot.modelWeights.ewmaRecency, CyanTelemetry)
            if (snapshot.modelWeights.liveKinematics > 0.0) {
              WeightBarRow("Live Kinematics", snapshot.modelWeights.liveKinematics, Color.White)
            }
            WeightBarRow(
              "Uniform Prior",
              snapshot.modelWeights.uniform,
              MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (snapshot.walkForwardTop5HitRate != null) {
              val top1Pct = (snapshot.walkForwardTop1HitRate ?: 0.0) * 100.0
              val top5Pct = snapshot.walkForwardTop5HitRate * 100.0
              val base1Pct = 100.0 / snapshot.wheelType.pocketCount
              val base5Pct = snapshot.walkForwardBaseline * 100.0
              Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.small,
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Column {
                    Text(
                      text = "Walk-Forward Top-1",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                      text = String.format("%.1f%% (base %.1f%%)", top1Pct, base1Pct),
                      style = MaterialTheme.typography.labelMedium,
                      color = if (top1Pct >= base1Pct) EmeraldPrimary else MaterialTheme.colorScheme.onSurface,
                    )
                  }
                  Column(horizontalAlignment = Alignment.End) {
                    Text(
                      text = "Walk-Forward Top-5",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                      text = String.format("%.1f%% (base %.1f%%)", top5Pct, base5Pct),
                      style = MaterialTheme.typography.labelMedium,
                      color = if (top5Pct >= base5Pct) EmeraldPrimary else MaterialTheme.colorScheme.onSurface,
                    )
                  }
                }
              }
            }
          }
        }
      }

      // 1b. Wheel Angle & DFT Fourier Harmonics (Tilt / Oval / Diamond)
      item {
        val ws = snapshot.wheelCircularStats
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shape = MaterialTheme.shapes.medium,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "Wheel Angle & Harmonics",
                style = MaterialTheme.typography.titleMedium,
              )
              Text(
                text = String.format("Rayleigh p=%.3f", ws.rayleighPValue),
                style = MaterialTheme.typography.labelMedium,
                color = if (ws.rayleighPValue < 0.05) ChampagneGold else MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Text(
              text =
                if (snapshot.totalSpins >= 3) {
                  String.format(
                    "Mean angle μ = %.1f° · Resultant R = %.3f · von Mises κ = %.2f · Repeats: %d",
                    ws.meanAngleDeg,
                    ws.resultantLength,
                    ws.kappa,
                    snapshot.repeatHitCount,
                  )
                } else {
                  "Need at least 3 recorded hits to measure wheel angle clustering."
                },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            snapshot.fourierHarmonics.take(3).forEach { harmonic ->
              val label =
                when (harmonic.order) {
                  1 -> "k=1 Tilt Dipole (phase ${String.format("%.0f°", harmonic.phaseDeg)})"
                  2 -> "k=2 Oval Symmetry (phase ${String.format("%.0f°", harmonic.phaseDeg)})"
                  3 -> "k=3 Diamond Tri-lobe (phase ${String.format("%.0f°", harmonic.phaseDeg)})"
                  else -> "k=${harmonic.order} Harmonic (phase ${String.format("%.0f°", harmonic.phaseDeg)})"
                }
              WeightBarRow(
                label = label,
                fraction = harmonic.powerShare.coerceIn(0.0, 1.0),
                color = if (harmonic.powerShare >= 0.45 && snapshot.wheelCircularStats.rayleighPValue < 0.05) ChampagneGold else CyanTelemetry,
              )
            }
          }
        }
      }

      // 2. Physical Wheel 6-Sector Chart
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shape = MaterialTheme.shapes.medium,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "Physical Wheel Sector Bias",
                style = MaterialTheme.typography.titleMedium,
              )
              Text(
                text = "χ² = ${String.format("%.2f", snapshot.chiSquareSector)} (p=${String.format("%.3f", snapshot.pValueSector)})",
                style = MaterialTheme.typography.labelMedium,
                color =
                  if (snapshot.pValueSector < 0.05) ChampagneGold
                  else MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            SectorProbabilityChart(
              sectors = snapshot.sectorStats,
              pocketCount = snapshot.wheelType.pocketCount,
            )
          }
        }
      }

      // 3. Call Sector Edge (Voisins, Tiers, Orphelins, Jeu Zero)
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shape = MaterialTheme.shapes.medium,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "French Call Sectors",
              style = MaterialTheme.typography.titleMedium,
            )
            snapshot.callSectorStats.forEach { stat ->
              Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.small,
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(stat.callSector.title, style = MaterialTheme.typography.titleSmall)
                    Text(
                      text = stat.callSector.subtitle,
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Column(horizontalAlignment = Alignment.End) {
                    Text(
                      text = String.format("%.1f%%", stat.probability * 100.0),
                      style = MaterialTheme.typography.titleSmall,
                      color = if (stat.lift >= 1.1) ChampagneGold else EmeraldPrimary,
                    )
                    Text(
                      text = String.format("Lift %.2f×", stat.lift),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }
          }
        }
      }

      // 4. Markov Dealer Signature Offset Histogram
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shape = MaterialTheme.shapes.medium,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "Markov Angular Offset (${snapshot.activeDirection.name})",
              style = MaterialTheme.typography.titleMedium,
            )
            Text(
              text =
                String.format(
                  "Dominant step: %+d pkt (%.0f°) · Step R=%.2f (p=%.3f)",
                  snapshot.dominantStepOffsetPockets,
                  snapshot.dominantStepAngleDeg,
                  snapshot.stepCircularStats.resultantLength,
                  snapshot.stepCircularStats.rayleighPValue,
                ),
              style = MaterialTheme.typography.bodySmall,
              color = if (snapshot.stepCircularStats.rayleighPValue < 0.05) ChampagneGold else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (snapshot.speedOffsetModel.sampleCount > 0) {
              val spd = snapshot.speedOffsetModel
              Text(
                text =
                  String.format(
                    "Speed-offset regression: n=%d · avg %.1f RPM · corr r=%.2f%s",
                    spd.sampleCount,
                    spd.avgWheelRpm,
                    spd.offsetCorrelation,
                    spd.predictedOffsetPockets?.let { String.format(" · pred %+.1f pkt", it) } ?: "",
                  ),
                style = MaterialTheme.typography.labelSmall,
                color = CyanTelemetry,
              )
            }
            MarkovOffsetHistogram(bins = snapshot.markovOffsetBins)
          }
        }
      }

      // 5. Outside Bet Probabilities
      item {
        val ob = snapshot.outsideBets
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shape = MaterialTheme.shapes.medium,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = "Outside Bet Posterior Probabilities",
              style = MaterialTheme.typography.titleMedium,
            )
            WeightBarRow("Red", ob.redProb, CrimsonPocket)
            WeightBarRow("Black", ob.blackProb, MaterialTheme.colorScheme.onSurface)
            WeightBarRow("Zero / 00", ob.greenProb, GreenZeroPocket)
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              OutsideStat("Even", ob.evenProb)
              OutsideStat("Odd", ob.oddProb)
              OutsideStat("1–18", ob.lowProb)
              OutsideStat("19–36", ob.highProb)
            }
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              OutsideStat("1st 12", ob.dozen1Prob)
              OutsideStat("2nd 12", ob.dozen2Prob)
              OutsideStat("3rd 12", ob.dozen3Prob)
            }
          }
        }
      }

      item { Spacer(Modifier.height(72.dp)) }
    }
  }
}

@Composable
private fun WeightBarRow(label: String, fraction: Double, color: Color) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(label, style = MaterialTheme.typography.bodySmall)
      Text(
        text = String.format("%.1f%%", fraction * 100.0),
        style = MaterialTheme.typography.labelMedium,
        color = color,
      )
    }
    LinearProgressIndicator(
      progress = { fraction.toFloat().coerceIn(0f, 1f) },
      modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
      color = color,
      trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
  }
}

@Composable
private fun OutsideStat(label: String, prob: Double) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainer,
    shape = MaterialTheme.shapes.small,
  ) {
    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = String.format("%.1f%%", prob * 100.0),
        style = MaterialTheme.typography.titleSmall,
      )
    }
  }
}
