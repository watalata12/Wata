package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ai.AiForecastState
import com.example.engine.PocketColor
import com.example.engine.PredictionSnapshot
import com.example.engine.WheelGeometry
import com.example.ui.theme.BlackPocket
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonPocket
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GreenZeroPocket
import com.example.watcher.PhysicsTelemetrySnapshot

@Composable
fun NextSpinCallCard(
  snapshot: PredictionSnapshot,
  aiState: AiForecastState,
  physics: PhysicsTelemetrySnapshot,
  isWatcherRunning: Boolean,
  onAskAiForecast: () -> Unit,
  onAiScanScreen: () -> Unit,
  onStartWatcher: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val wheelType = snapshot.wheelType
  val readyForecast = (aiState as? AiForecastState.Ready)?.forecast

  val primaryPocketId =
    readyForecast?.primaryPocketId
      ?: snapshot.topPockets.firstOrNull()?.pocket?.pocketId
      ?: snapshot.recommendedCenter.pocketId
  val primaryPocket = WheelGeometry.pocketById(wheelType, primaryPocketId)

  val confidencePct =
    readyForecast?.confidencePercent ?: snapshot.confidenceScore.toInt()
  val speedSummary =
    readyForecast?.ballSpeedAssessment ?: physics.estimatedBallSpeedLabel
  val bounceAngleSummary =
    readyForecast?.bounceAndAngleAssessment
      ?: "Jump ${String.format("%.2f", physics.bounceImpulseIndex)} · Tilt ${String.format("%.1f°", physics.tableTiltDeg)}"

  Card(
    modifier = modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    border = BorderStroke(1.5.dp, ChampagneGold.copy(alpha = 0.75f)),
    shape = MaterialTheme.shapes.large,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = ChampagneGold,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text =
              if (readyForecast != null) "GEMINI AI · 1-NUMBER CALL"
              else "NEXT NUMBER (PHYSICS + MATH)",
            style = MaterialTheme.typography.labelLarge,
            color = ChampagneGold,
          )
        }

        Surface(
          color = EmeraldPrimary.copy(alpha = 0.16f),
          shape = MaterialTheme.shapes.small,
        ) {
          Text(
            text = "$confidencePct% SIGNAL",
            style = MaterialTheme.typography.labelMedium,
            color = EmeraldPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }

      // Single-Number Giant Hero Badge + Live Physics Summary
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        val heroBg =
          when (primaryPocket.color) {
            PocketColor.GREEN -> GreenZeroPocket
            PocketColor.RED -> CrimsonPocket
            PocketColor.BLACK -> BlackPocket
          }
        Surface(
          color = heroBg,
          shape = CircleShape,
          border = BorderStroke(3.dp, ChampagneGold),
          modifier = Modifier.size(82.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Text(
              text = primaryPocket.displayLabel,
              style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.ExtraBold),
              color = Color.White,
            )
          }
        }

        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          PhysicsMetricRow("Ball & Rotor", speedSummary)
          PhysicsMetricRow("Bounce & Angle", bounceAngleSummary)
          PhysicsMetricRow("Telemetry", "${snapshot.totalSpins} spins · ${snapshot.biasVerdict.title}")
        }
      }

      when (aiState) {
        is AiForecastState.Loading -> {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = ChampagneGold,
            )
            Text(
              text = "Gemini AI is inspecting ball speed, bounce, tilt & spin history…",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        is AiForecastState.Ready -> {
          Text(
            text = aiState.forecast.reason,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
        is AiForecastState.Error -> {
          Text(
            text = "AI error: ${aiState.message}",
            style = MaterialTheme.typography.bodySmall,
            color = CrimsonAlert,
          )
        }
        is AiForecastState.Idle -> {
          Text(
            text =
              if (snapshot.totalSpins == 0) {
                "Tap Start Auto Watch over your roulette table so AI reads ball speed, angle & numbers."
              } else {
                "Tap Ask Gemini AI to combine speed, tilt, bounce & wheel math into 1 number."
              },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(
          onClick = if (isWatcherRunning) onAiScanScreen else onStartWatcher,
          modifier = Modifier.weight(1f).testTag("next_call_primary_btn"),
        ) {
          Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(if (isWatcherRunning) "AI Scan Screen" else "Start Auto Watch")
        }

        FilledTonalButton(
          onClick = onAskAiForecast,
          enabled = aiState !is AiForecastState.Loading,
          modifier = Modifier.weight(1f).testTag("ask_gemini_ai_btn"),
        ) {
          Icon(
            imageVector = Icons.Filled.Refresh,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text("Ask Gemini AI")
        }
      }

      Text(
        text = "Probability & physics estimate — random/RNG spins cannot be guaranteed.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun PhysicsMetricRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.width(8.dp))
    Text(
      text = value,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}
