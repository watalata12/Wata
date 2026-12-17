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
            WeightBarRow("Markov Signature", snapshot.modelWeights.markovSignature, ChampagneGold)
            WeightBarRow("EWMA Recency", snapshot.modelWeights.ewmaRecency, CyanTelemetry)
            if (snapshot.modelWeights.liveKinematics > 0.0) {
              WeightBarRow("Live Kinematics", snapshot.modelWeights.liveKinematics, Color.White)
            }
            WeightBarRow(
              "Uniform Prior",
              snapshot.modelWeights.uniform,
              MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
              text = "Tracks pocket displacement Δ between consecutive spins to detect dealer release consistency.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
