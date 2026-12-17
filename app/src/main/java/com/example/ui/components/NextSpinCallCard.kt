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
      ?: (if (physics.isSpinInMotion) physics.liveKinematicTargetId else null)
      ?: snapshot.topPockets.firstOrNull()?.pocket?.pocketId
      ?: snapshot.recommendedCenter.pocketId
  val primaryPocket = WheelGeometry.pocketById(wheelType, primaryPocketId)

  val confidencePct =
    readyForecast?.confidencePercent ?: snapshot.confidenceScore.toInt()

  val speedSummary =
    readyForecast?.ballSpeedAssessment
      ?: if (physics.estimatedBallRpm > 1.0) {
        val lapSec = if (physics.ballLapMs > 0.0) String.format("%.2fs/lap", physics.ballLapMs / 1000.0) else ""
        val rotorTxt = if (physics.estimatedRotorRpm > 0.5) " · Rotor ${String.format("%.1f", physics.estimatedRotorRpm)} RPM" else ""
        "${String.format("%.1f RPM", physics.estimatedBallRpm)} ($lapSec)$rotorTxt"
      } else {
        "${physics.spinCyclePhase.label} (waiting for spin)"
      }

  val bounceSummary =
    if (physics.isSpinInMotion || physics.spinBounceCount > 0) {
      "${physics.spinBounceCount} bounces · Jump ${String.format("%.2f", physics.bounceImpulseIndex)}"
    } else {
      readyForecast?.bounceAndAngleAssessment ?: "0 bounces · Jump 0.00"
    }

  val tableTiltText = physics.tableTiltSummary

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
          modifier = Modifier.weight(1f),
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
              if (readyForecast != null) "ASTRA AI · PRE-SPIN 1-NUMBER"
              else "PRE-SPIN CALL (BEFORE DROP)",
            style = MaterialTheme.typography.labelLarge,
            color = ChampagneGold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }

      // Single-Number Giant Hero Badge + Live Table Physics Summary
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
          if (lastHitPocketId != null) {
            val lastHitPocket = WheelGeometry.pocketById(wheelType, lastHitPocketId)
            PhysicsMetricRow("Last Hit", "#${lastHitPocket.displayLabel} (${lastHitPocket.color.name})")
          }
          PhysicsMetricRow("Ball Speed", speedSummary)
          PhysicsMetricRow("Bounces", bounceSummary)
          PhysicsMetricRow("Table Tilt", tableTiltText)
          PhysicsMetricRow("Bias Data", "${snapshot.totalSpins} spins · ${snapshot.biasVerdict.title}")
          if (readyForecast != null && readyForecast.sectorReadNote.isNotBlank()) {
            val dropNote =
              if (readyForecast.dropWindowSec > 0.2) {
                " · Drop ~${String.format("%.1fs", readyForecast.dropWindowSec)}"
              } else ""
            PhysicsMetricRow("Astra Arc", "${readyForecast.sectorReadNote}$dropNote")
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
              text = "Astra AI is analyzing ball RPM, bounces, table slope & bias before drop…",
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
                "Start Watch and switch to your roulette table — Astra auto-predicts BEFORE the ball drops."
              } else {
                "Tap Ask Astra AI for an immediate 1-number pre-spin call using table tilt & wheel bias."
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
            text = if (isWatcherRunning) "Astra Scan" else "Start Watch",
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
            text = "Ask Astra AI",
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
            contentDescription = "Astra AI Tactician",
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
                text = "ASTRA AI TACTICIAN",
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
                  Icon(Icons.Filled.Close, contentDescription = "Close Astra Tactician")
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
                  "Analyze tilt & bounce",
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
                placeholder = { Text("Ask Astra AI about speed, bias, tilt…") },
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
                  contentDescription = "Send question to Astra AI",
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
                    text = "Astra AI thinking…",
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
