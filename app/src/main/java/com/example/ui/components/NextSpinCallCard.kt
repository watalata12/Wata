package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.AiForecastState
import com.example.ai.AstraTacticianState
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NextSpinCallCard(
  snapshot: PredictionSnapshot,
  aiState: AiForecastState,
  tacticianState: AstraTacticianState,
  physics: PhysicsTelemetrySnapshot,
  isWatcherRunning: Boolean,
  lastHitPocketId: Int? = null,
  onAskAiForecast: () -> Unit,
  onAiScanScreen: () -> Unit,
  onStartWatcher: () -> Unit,
  onAskAstraQuestion: (String) -> Unit,
  onDismissTactician: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val wheelType = snapshot.wheelType
  val readyForecast = (aiState as? AiForecastState.Ready)?.forecast
  var showTacticianBar by rememberSaveable { mutableStateOf(false) }
  var customPrompt by rememberSaveable { mutableStateOf("") }

  val primaryPocketId =
    readyForecast?.primaryPocketId
      ?: snapshot.topPockets.firstOrNull()?.pocket?.pocketId
      ?: snapshot.recommendedCenter.pocketId
  val primaryPocket = WheelGeometry.pocketById(wheelType, primaryPocketId)
  val primaryPred =
    snapshot.pocketPredictionsByIndex.firstOrNull { it.pocket.pocketId == primaryPocketId }
  val topProbPct = (primaryPred?.ensembleProb ?: (1.0 / wheelType.pocketCount)) * 100.0
  val topLift = primaryPred?.liftOverUniform ?: 1.0
  val isSpinInMotion = physics.isSpinInMotion
  val lockBadgeText = if (isSpinInMotion) "FROZEN MID-SPIN" else "LOCKED · BEFORE SPIN"
  val lockBadgeColor = if (isSpinInMotion) ChampagneGold else EmeraldPrimary
  val wheelAngleStats = snapshot.wheelCircularStats
  val stepStats = snapshot.stepCircularStats

  Card(
    modifier = modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    border = BorderStroke(2.dp, ChampagneGold),
    shape = MaterialTheme.shapes.large,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.weight(1f),
        ) {
          Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = ChampagneGold,
            modifier = Modifier.size(20.dp),
          )
          Text(
            text = "PRE-SPIN MATH CALL",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = ChampagneGold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        Surface(
          color = lockBadgeColor.copy(alpha = 0.2f),
          shape = MaterialTheme.shapes.small,
          border = BorderStroke(1.dp, lockBadgeColor.copy(alpha = 0.55f)),
        ) {
          Text(
            text = lockBadgeText,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = lockBadgeColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
          )
        }
      }

      // Giant Hero Number & Honest Edge Readout
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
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
          border = BorderStroke(4.dp, ChampagneGold),
          modifier = Modifier.size(96.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Text(
              text = primaryPocket.displayLabel,
              style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.ExtraBold),
              color = Color.White,
            )
          }
        }

        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "CALL #${primaryPocket.displayLabel}",
              style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
              color = MaterialTheme.colorScheme.onSurface,
            )
            Surface(
              color = if (topLift >= 1.25) ChampagneGold.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surface,
              shape = MaterialTheme.shapes.small,
            ) {
              Text(
                text = String.format("%.1f%% · %.2f×", topProbPct, topLift),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = if (topLift >= 1.25) ChampagneGold else EmeraldPrimary,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
              )
            }
          }
          Text(
            text =
              if (lastHitPocketId != null) {
                val lastHitPocket = WheelGeometry.pocketById(wheelType, lastHitPocketId)
                "Last hit: #${lastHitPocket.displayLabel} · ${snapshot.totalSpins} hits · p=${String.format("%.3f", snapshot.pValueSector)}"
              } else {
                "No spins read yet · Start Watch or add past hits"
              },
            style = MaterialTheme.typography.labelMedium,
            color = ChampagneGold,
          )
          Text(
            text =
              if (isSpinInMotion) {
                "Ball is spinning — target stays frozen until the next round lands."
              } else {
                "Locked before spin using wheel angle, Fourier tilt, circle step & speed regression."
              },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      // Compact real circular math telemetry strip
      Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          PhysicsMetricRow(
            label = "Wheel angle μ / R",
            value =
              if (snapshot.totalSpins >= 3) {
                String.format("%.1f° · R=%.2f (p=%.3f)", wheelAngleStats.meanAngleDeg, wheelAngleStats.resultantLength, wheelAngleStats.rayleighPValue)
              } else {
                "Need ≥3 hits"
              },
          )
          PhysicsMetricRow(
            label = "Circle step Δ (${snapshot.activeDirection.name})",
            value =
              if (snapshot.totalSpins >= 3) {
                String.format("%+d pkt (%.0f°) · R=%.2f", snapshot.dominantStepOffsetPockets, snapshot.dominantStepAngleDeg, stepStats.resultantLength)
              } else {
                "Need ≥3 hits"
              },
          )
          if (physics.estimatedBallRpm > 1.0 || snapshot.speedOffsetModel.sampleCount > 0) {
            PhysicsMetricRow(
              label = "Speed / offset fit",
              value =
                if (physics.estimatedBallRpm > 1.0) {
                  String.format("Ball %.1f RPM · n=%d", physics.estimatedBallRpm, snapshot.speedOffsetModel.sampleCount)
                } else {
                  String.format("Avg %.1f RPM · r=%.2f", snapshot.speedOffsetModel.avgWheelRpm, snapshot.speedOffsetModel.offsetCorrelation)
                },
            )
          }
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
              text = "Recomputing circular math & scanning visible history…",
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
            text = "Scan error: ${aiState.message}",
            style = MaterialTheme.typography.bodySmall,
            color = CrimsonAlert,
          )
        }
        is AiForecastState.Idle -> {
          Text(
            text =
              if (snapshot.totalSpins == 0) {
                "Start Watch and switch to your roulette table — OCR imports all visible past hits and locks the call before each spin."
              } else {
                "Tap Refresh Call to recompute and lock the next pre-spin number."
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
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
          modifier = Modifier.weight(1f).testTag("next_call_primary_btn"),
        ) {
          Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
          Spacer(Modifier.width(5.dp))
          Text(
            text = if (isWatcherRunning) "Read Hits" else "Start Watch",
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
          )
        }

        FilledTonalButton(
          onClick = onAskAiForecast,
          enabled = aiState !is AiForecastState.Loading,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
          modifier = Modifier.weight(1f).testTag("ask_gemini_ai_btn"),
        ) {
          Icon(
            imageVector = Icons.Filled.Refresh,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
          Spacer(Modifier.width(5.dp))
          Text(
            text = "Refresh Call",
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
          )
        }

        IconButton(
          onClick = { showTacticianBar = !showTacticianBar },
          modifier = Modifier.testTag("toggle_astra_tactician_btn"),
        ) {
          Icon(
            imageVector = Icons.Filled.Psychology,
            contentDescription = "Math breakdown",
            tint = if (showTacticianBar) ChampagneGold else MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      AnimatedVisibility(visible = showTacticianBar || tacticianState !is AstraTacticianState.Idle) {
        Surface(
          color = MaterialTheme.colorScheme.surface,
          shape = MaterialTheme.shapes.medium,
          border = BorderStroke(1.dp, EmeraldPrimary.copy(alpha = 0.4f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "MATH BREAKDOWN",
                style = MaterialTheme.typography.labelMedium,
                color = EmeraldPrimary,
              )
              if (tacticianState !is AstraTacticianState.Idle || showTacticianBar) {
                IconButton(
                  onClick = {
                    showTacticianBar = false
                    onDismissTactician()
                  },
                  modifier = Modifier.testTag("close_astra_tactician_btn"),
                ) {
                  Icon(Icons.Filled.Close, contentDescription = "Close math breakdown")
                }
              }
            }

            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              val presets =
                listOf(
                  "Why ${primaryPocket.displayLabel}?",
                  "Analyze angle & step",
                  "Bias vs random check",
                )
              presets.forEach { q ->
                AssistChip(
                  onClick = { onAskAstraQuestion(q) },
                  label = { Text(q, maxLines = 1, softWrap = false) },
                )
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedTextField(
                value = customPrompt,
                onValueChange = { customPrompt = it },
                placeholder = { Text("Ask about angle, step, Fourier, p-value…") },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("astra_question_input"),
              )
              IconButton(
                onClick = {
                  val q = customPrompt.trim()
                  if (q.isNotEmpty()) {
                    onAskAstraQuestion(q)
                    customPrompt = ""
                  }
                },
                enabled = customPrompt.isNotBlank() && tacticianState !is AstraTacticianState.Loading,
                modifier = Modifier.testTag("astra_question_send_btn"),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Filled.Send,
                  contentDescription = "Ask math breakdown",
                  tint = ChampagneGold,
                )
              }
            }

            when (tacticianState) {
              is AstraTacticianState.Idle -> Unit
              is AstraTacticianState.Loading -> {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                  Text(
                    text = "Calculating…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
              is AstraTacticianState.Streaming -> {
                Text(
                  text = tacticianState.text,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
              }
              is AstraTacticianState.Ready -> {
                Text(
                  text = tacticianState.text,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
              }
              is AstraTacticianState.Error -> {
                Text(
                  text = tacticianState.message,
                  style = MaterialTheme.typography.bodySmall,
                  color = CrimsonAlert,
                )
              }
            }
          }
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
      maxLines = 1,
    )
    Spacer(Modifier.width(8.dp))
    Text(
      text = value,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurface,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}
