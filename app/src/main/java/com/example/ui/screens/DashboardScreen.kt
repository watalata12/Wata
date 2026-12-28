package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoGraph
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.RotateLeft
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.BiasVerdict
import com.example.engine.CalibrationMode
import com.example.engine.PocketColor
import com.example.engine.PocketInfo
import com.example.engine.PocketPrediction
import com.example.engine.PredictionSnapshot
import com.example.engine.SpinDirection
import com.example.engine.SpinObservation
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import com.example.ui.WheelUiState
import com.example.ui.components.DashboardAutoWatchBanner
import com.example.ui.components.NextSpinCallCard
import com.example.ui.components.RouletteWheelCanvas
import com.example.ui.theme.BlackPocket
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonPocket
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GreenZeroPocket
import com.example.ui.theme.OutlineBright

@Composable
fun DashboardScreen(
  uiState: WheelUiState,
  onOpenNumberPad: () -> Unit,
  onToggleDirection: () -> Unit,
  onToggleWheelType: (WheelType) -> Unit,
  onUndoSpin: () -> Unit,
  onInspectPocket: (Int?) -> Unit,
  onOpenLiveReader: () -> Unit,
  onRunCalibrationTest: (CalibrationMode) -> Unit,
  onStartAutoWatcher: () -> Unit,
  onToggleWatcherPause: () -> Unit,
  onStopAutoWatcher: () -> Unit,
  onAskAiForecast: () -> Unit,
  onAiScanScreen: () -> Unit,
  onAskAstraQuestion: (String) -> Unit,
  onDismissAstraTactician: () -> Unit,
  onDismissCloudError: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val snapshot = uiState.prediction
  val activeSession = uiState.activeSession

  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
      modifier = Modifier.fillMaxSize().widthIn(max = 720.dp),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (!uiState.cloudErrorMessage.isNullOrBlank()) {
        item {
          Surface(
            color = CrimsonAlert.copy(alpha = 0.14f),
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, CrimsonAlert.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth().testTag("cloud_error_banner"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = uiState.cloudErrorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = CrimsonAlert,
                modifier = Modifier.weight(1f),
              )
              IconButton(onClick = onDismissCloudError) {
                Icon(
                  imageVector = Icons.Filled.Close,
                  contentDescription = stringResource(R.string.close),
                  tint = CrimsonAlert,
                )
              }
            }
          }
        }
      }

      // 1. Header Telemetry Strip
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
              )
              if (activeSession?.isSimulationTest == true) {
                Surface(
                  color = MaterialTheme.colorScheme.secondaryContainer,
                  shape = MaterialTheme.shapes.small,
                ) {
                  Text(
                    text = "SIM TEST",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                  )
                }
              }
            }
            Text(
              text = activeSession?.name ?: "Table 1 · Live Wheel",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }

          Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            AssistChip(
              onClick = {
                val next =
                  if (snapshot.wheelType == WheelType.EUROPEAN) WheelType.AMERICAN
                  else WheelType.EUROPEAN
                onToggleWheelType(next)
              },
              label = { Text(snapshot.wheelType.shortLabel) },
              modifier = Modifier.testTag("wheel_type_chip"),
              colors =
                AssistChipDefaults.assistChipColors(
                  containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                  labelColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
            AssistChip(
              onClick = onToggleDirection,
              leadingIcon = {
                Icon(
                  imageVector =
                    if (uiState.activeDirection == SpinDirection.CW) Icons.Filled.RotateRight
                    else Icons.Filled.RotateLeft,
                  contentDescription = stringResource(R.string.toggle_spin_direction),
                  modifier = Modifier.size(18.dp),
                )
              },
              label = { Text(uiState.activeDirection.name) },
              modifier = Modifier.testTag("direction_chip"),
              colors =
                AssistChipDefaults.assistChipColors(
                  containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                  labelColor = MaterialTheme.colorScheme.primary,
                ),
            )
          }
        }
      }

      // 1b. Hero Next Spin Call Card (Astra AI + Physics + Ensemble)
      item {
        NextSpinCallCard(
          snapshot = snapshot,
          aiState = uiState.aiForecastState,
          tacticianState = uiState.astraTacticianState,
          physics = uiState.physics,
          isWatcherRunning = uiState.watcherState.isRunning,
          lastHitPocketId = uiState.spins.lastOrNull()?.pocketId,
          onAskAiForecast = onAskAiForecast,
          onAiScanScreen = onAiScanScreen,
          onStartWatcher = onStartAutoWatcher,
          onAskAstraQuestion = onAskAstraQuestion,
          onDismissTactician = onDismissAstraTactician,
        )
      }

      // 1c. Automated Screen Watcher Controls
      item {
        DashboardAutoWatchBanner(
          watcherState = uiState.watcherState,
          watcherConfig = uiState.watcherConfig,
          onStartWatcher = onStartAutoWatcher,
          onTogglePause = onToggleWatcherPause,
          onStopWatcher = onStopAutoWatcher,
          onOpenWatcherSettings = onOpenLiveReader,
        )
      }

      // 2. Recorded Hit Numbers & Frequency Matrix
      item {
        HitNumbersFrequencyMatrixCard(
          spins = uiState.spins,
          wheelType = snapshot.wheelType,
          snapshot = snapshot,
          onOpenNumberPad = onOpenNumberPad,
          onUndoSpin = onUndoSpin,
        )
      }

      // 3. Radial Wheel Heatmap Canvas
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shape = MaterialTheme.shapes.large,
        ) {
          Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.wheel_heatmap_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
              if (snapshot.hasLiveKinematics) {
                Surface(
                  color = MaterialTheme.colorScheme.primaryContainer,
                  shape = MaterialTheme.shapes.small,
                ) {
                  Text(
                    text = "LIVE PHYSICS FUSED",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                  )
                }
              } else {
                Text(
                  text = stringResource(R.string.tap_pocket_hint),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }

            Spacer(Modifier.height(4.dp))

            RouletteWheelCanvas(
              snapshot = snapshot,
              selectedPocketId = uiState.inspectedPocket?.pocket?.pocketId,
              lastSpunPocketId = uiState.spins.lastOrNull()?.pocketId,
              onPocketTapped = { id ->
                onInspectPocket(
                  if (uiState.inspectedPocket?.pocket?.pocketId == id) null else id
                )
              },
            )

            // Inspected pocket detail panel
            AnimatedVisibility(visible = uiState.inspectedPocket != null) {
              uiState.inspectedPocket?.let { inspected ->
                InspectedPocketPanel(
                  prediction = inspected,
                  onClose = { onInspectPocket(null) },
                )
              }
            }
          }
        }
      }

      // 4. Empty-State Quick Start Card (shown when < 5 spins)
      if (uiState.spins.size < 5) {
        item {
          Card(
            colors =
              CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
              ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
            shape = MaterialTheme.shapes.medium,
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                  imageVector = Icons.Filled.Science,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                  text = stringResource(R.string.quickstart_title),
                  style = MaterialTheme.typography.titleMedium,
                )
              }
              Text(
                text = stringResource(R.string.quickstart_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Button(
                  onClick = onOpenNumberPad,
                  modifier = Modifier.weight(1f).testTag("quickstart_log_btn"),
                ) {
                  Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text(stringResource(R.string.log_spin))
                }
                OutlinedButton(
                  onClick = { onRunCalibrationTest(CalibrationMode.PHYSICAL_TILT_SECTOR) },
                  modifier = Modifier.weight(1f).testTag("quickstart_sim_btn"),
                ) {
                  Text(stringResource(R.string.test_tilted_wheel))
                }
              }
            }
          }
        }
      }

      // 5. Recommended Sector & Top 5 Predictions Card
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shape = MaterialTheme.shapes.medium,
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
              Column {
                Text(
                  text = stringResource(R.string.predicted_outcomes_title),
                  style = MaterialTheme.typography.titleMedium,
                )
                Text(
                  text = "Confidence ${String.format("%.0f%%", snapshot.confidenceScore)} · ${snapshot.recommendedCallSector.callSector.title}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.secondary,
                )
              }
              FilledTonalButton(
                onClick = onOpenLiveReader,
                modifier = Modifier.testTag("open_live_reader_btn"),
              ) {
                Icon(Icons.Filled.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.live_tap))
              }
            }

            // 5-Pocket Neighbor Call Strip
            Surface(
              color = MaterialTheme.colorScheme.surfaceContainerHigh,
              shape = MaterialTheme.shapes.small,
              border = BorderStroke(1.dp, ChampagneGold.copy(alpha = 0.4f)),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = "5-POCKET SECTOR (${snapshot.recommendedCenter.displayLabel} ± 2)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary,
                  )
                  Spacer(Modifier.height(6.dp))
                  Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    snapshot.recommendedNeighbors.forEach { nb ->
                      PocketBadge(
                        pocket = nb,
                        isHighlighted = nb.pocketId == snapshot.recommendedCenter.pocketId,
                      )
                    }
                  }
                }
                Column(horizontalAlignment = Alignment.End) {
                  Text(
                    text = String.format("%.1f%%", snapshot.neighborClusterProbability * 100.0),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary,
                  )
                  val baseCluster = (5.0 / snapshot.wheelType.pocketCount) * 100.0
                  Text(
                    text = String.format("Base %.1f%%", baseCluster),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }

            // Top 5 Ranked Individual Pockets
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              snapshot.topPockets.forEachIndexed { rank, item ->
                TopPocketRow(
                  rank = rank + 1,
                  prediction = item,
                  onClick = { onInspectPocket(item.pocket.pocketId) },
                )
              }
            }
          }
        }
      }

      // 6. Statistical Bias & Walk-Forward Validation Card
      item {
        BiasDiagnosticsCard(snapshot = snapshot)
      }

      item { Spacer(Modifier.height(72.dp)) }
    }
  }
}

@Composable
private fun InspectedPocketPanel(
  prediction: PocketPrediction,
  onClose: () -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    shape = MaterialTheme.shapes.medium,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          PocketBadge(pocket = prediction.pocket, isHighlighted = true)
          Column {
            Text(
              text = "Pocket ${prediction.pocket.displayLabel} · Ensemble ${String.format("%.2f%%", prediction.ensembleProb * 100.0)}",
              style = MaterialTheme.typography.titleSmall,
            )
            Text(
              text = "Hits: ${prediction.observedCount} (Exp ${String.format("%.1f", prediction.expectedCount)}) · Lift ${String.format("%.2f×", prediction.liftOverUniform)}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        IconButton(onClick = onClose, modifier = Modifier.testTag("close_pocket_inspect")) {
          Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close))
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        MiniMetric("Bayesian", String.format("%.2f%%", prediction.bayesianProb * 100))
        MiniMetric("Fourier", String.format("%.2f%%", prediction.fourierProb * 100))
        MiniMetric("Markov", String.format("%.2f%%", prediction.markovProb * 100))
        MiniMetric("EWMA", String.format("%.2f%%", prediction.ewmaProb * 100))
      }
    }
  }
}

@Composable
private fun TopPocketRow(
  rank: Int,
  prediction: PocketPrediction,
  onClick: () -> Unit,
) {
  Surface(
    onClick = onClick,
    color = MaterialTheme.colorScheme.surfaceContainer,
    shape = MaterialTheme.shapes.small,
    modifier = Modifier.fillMaxWidth().testTag("top_pocket_row_$rank"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = "#$rank",
        style = MaterialTheme.typography.labelMedium,
        color = if (rank == 1) ChampagneGold else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.width(24.dp),
      )
      PocketBadge(pocket = prediction.pocket, isCompact = true)
      Column(modifier = Modifier.weight(1f)) {
        LinearProgressIndicator(
          progress = { (prediction.ensembleProb * 12.0).toFloat().coerceIn(0.05f, 1f) },
          modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
          color = if (rank == 1) ChampagneGold else EmeraldPrimary,
          trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
        Spacer(Modifier.height(3.dp))
        Text(
          text = "Observed ${prediction.observedCount}× · Lift ${String.format("%.2f×", prediction.liftOverUniform)}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Text(
        text = String.format("%.2f%%", prediction.ensembleProb * 100.0),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
  }
}

@Composable
private fun BiasDiagnosticsCard(snapshot: com.example.engine.PredictionSnapshot) {
  val verdictColor =
    when (snapshot.biasVerdict) {
      BiasVerdict.SIGNIFICANT_BIAS -> ChampagneGold
      BiasVerdict.WATCH_DRIFT -> MaterialTheme.colorScheme.tertiary
      BiasVerdict.UNIFORM -> EmeraldPrimary
      BiasVerdict.INSUFFICIENT_DATA -> MaterialTheme.colorScheme.onSurfaceVariant
    }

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
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Icon(
            imageVector = Icons.Filled.Insights,
            contentDescription = null,
            tint = verdictColor,
          )
          Text(
            text = stringResource(R.string.bias_diagnostics_title),
            style = MaterialTheme.typography.titleMedium,
          )
        }
        Surface(
          color = verdictColor.copy(alpha = 0.16f),
          shape = MaterialTheme.shapes.small,
          border = BorderStroke(1.dp, verdictColor.copy(alpha = 0.5f)),
        ) {
          Text(
            text = snapshot.biasVerdict.title,
            style = MaterialTheme.typography.labelMedium,
            color = verdictColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }

      Text(
        text = snapshot.biasVerdict.description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        MiniMetric("χ² Sector", String.format("%.2f", snapshot.chiSquareSector))
        MiniMetric("p-Value", String.format("%.3f", snapshot.pValueSector))
        MiniMetric("KL Div", String.format("%.4f", snapshot.klDivergence))
        MiniMetric(
          "Entropy",
          String.format("%.2f/%.2f", snapshot.shannonEntropy, snapshot.maxEntropy),
        )
      }

      if (snapshot.walkForwardTop5HitRate != null) {
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainerHigh,
          shape = MaterialTheme.shapes.small,
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Icon(
                imageVector = Icons.Filled.AutoGraph,
                contentDescription = null,
                tint = EmeraldPrimary,
                modifier = Modifier.size(18.dp),
              )
              Column {
                Text(
                  text = "Walk-Forward Top-5 / Top-1 Hit Rate",
                  style = MaterialTheme.typography.labelLarge,
                )
                val top1Str =
                  snapshot.walkForwardTop1HitRate?.let { String.format(" · Top-1 %.1f%%", it * 100.0) } ?: ""
                Text(
                  text = "Across ${snapshot.evaluatedSpins} causal spins (base ${String.format("%.1f%%", snapshot.walkForwardBaseline * 100)})$top1Str",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            val hitPct = snapshot.walkForwardTop5HitRate * 100.0
            val baselinePct = snapshot.walkForwardBaseline * 100.0
            Text(
              text = String.format("%.1f%%", hitPct),
              style = MaterialTheme.typography.titleMedium,
              color = if (hitPct >= baselinePct) EmeraldPrimary else CrimsonAlert,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun HitNumbersFrequencyMatrixCard(
  spins: List<SpinObservation>,
  wheelType: WheelType,
  snapshot: PredictionSnapshot,
  onOpenNumberPad: () -> Unit,
  onUndoSpin: () -> Unit,
) {
  val lastSpin = spins.lastOrNull()
  val hitCountsByPocket = remember(spins) {
    spins.groupingBy { it.pocketId }.eachCount()
  }
  val hotPockets = remember(hitCountsByPocket, wheelType) {
    hitCountsByPocket.entries
      .sortedByDescending { it.value }
      .take(6)
      .map { (pocketId, count) ->
        WheelGeometry.pocketById(wheelType, pocketId) to count
      }
  }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    shape = MaterialTheme.shapes.large,
    modifier = Modifier.fillMaxWidth().testTag("hit_numbers_frequency_card"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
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
            imageVector = Icons.Filled.Insights,
            contentDescription = null,
            tint = EmeraldPrimary,
            modifier = Modifier.size(20.dp),
          )
          Text(
            text = "HIT NUMBERS & FREQUENCY",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
          )
        }

        Surface(
          color = EmeraldPrimary.copy(alpha = 0.12f),
          shape = MaterialTheme.shapes.small,
        ) {
          Text(
            text = "${spins.size} SPINS RECORDED",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = EmeraldPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }

      if (spins.isEmpty()) {
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          shape = MaterialTheme.shapes.medium,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "No spin outcomes recorded yet",
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = "Log spins using the + button below or start Screen Watcher to track live tables.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center,
            )
            Button(
              onClick = onOpenNumberPad,
              modifier = Modifier.testTag("log_first_spin_button"),
            ) {
              Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(6.dp))
              Text("Log Spin Outcome")
            }
          }
        }
      } else {
        // Last Hit Highlight Banner
        if (lastSpin != null) {
          val lastPocket = WheelGeometry.pocketById(wheelType, lastSpin.pocketId)
          val count = hitCountsByPocket[lastSpin.pocketId] ?: 1
          Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, ChampagneGold.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                PocketBadge(pocket = lastPocket, isCompact = false, isHighlighted = true)
                Column {
                  Text(
                    text = "LATEST HIT: #${lastPocket.displayLabel} (${lastPocket.color.name})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                  )
                  Text(
                    text = "Hit $count time${if (count > 1) "s" else ""} in this session · Spin #${spins.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }

              IconButton(
                onClick = onUndoSpin,
                modifier = Modifier.testTag("undo_spin_button"),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Filled.Undo,
                  contentDescription = stringResource(R.string.undo_spin),
                  tint = MaterialTheme.colorScheme.primary,
                )
              }
            }
          }
        }

        // Full Hit Sequence (Horizontal scrollable badges newest to oldest)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = "Spin History Sequence (Newest to Oldest):",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(spins.reversed().withIndex().toList()) { (revIdx, spin) ->
              val pocket = WheelGeometry.pocketById(wheelType, spin.pocketId)
              val spinNumber = spins.size - revIdx
              Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
              ) {
                PocketBadge(pocket = pocket, isCompact = true, isHighlighted = revIdx == 0)
                Text(
                  text = "#$spinNumber",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }

        // Hot Numbers (Frequencies) Leaderboard
        if (hotPockets.isNotEmpty()) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "Hot Numbers (Most Frequent Hits):",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              hotPockets.take(4).forEach { (pocket, count) ->
                val pct = (count.toDouble() / spins.size.toDouble()) * 100.0
                Surface(
                  color = MaterialTheme.colorScheme.surfaceContainerHigh,
                  shape = MaterialTheme.shapes.small,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                  modifier = Modifier.weight(1f),
                ) {
                  Column(
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                  ) {
                    PocketBadge(pocket = pocket, isCompact = true)
                    Text(
                      text = "${count}x (${String.format("%.0f%%", pct)})",
                      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                      color = MaterialTheme.colorScheme.onSurface,
                    )
                  }
                }
              }
            }
          }
        }

        // Mathematical Genius Signals (Bayes lift, Kelly sizing, Chi2 bias)
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          shape = MaterialTheme.shapes.medium,
          border = BorderStroke(1.dp, ChampagneGold.copy(alpha = 0.35f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            val topPocket = snapshot.topPockets.firstOrNull()
            val probPct = (topPocket?.ensembleProb ?: (1.0 / wheelType.pocketCount)) * 100.0
            val lift = topPocket?.liftOverUniform ?: 1.0
            val kellyF =
              (((35.0 * (topPocket?.ensembleProb ?: 0.027)) - (1.0 - (topPocket?.ensembleProb ?: 0.027))) / 35.0)
                .coerceIn(0.0, 0.15) * 100.0

            MiniMetric(label = "Top Pick Edge", value = String.format("%.1f%% (%.2fx)", probPct, lift))
            MiniMetric(label = "Kelly Stake f*", value = if (kellyF > 0.1) String.format("%.1f%%", kellyF) else "Flat")
            MiniMetric(
              label = "Chi² p-value",
              value = if (snapshot.totalSpins >= 10) String.format("%.3f", snapshot.pValueSector) else "Need data",
            )
          }
        }
      }
    }
  }
}

@Composable
fun PocketBadge(
  pocket: PocketInfo,
  isCompact: Boolean = false,
  isHighlighted: Boolean = false,
) {
  val bg =
    when (pocket.color) {
      PocketColor.GREEN -> GreenZeroPocket
      PocketColor.RED -> CrimsonPocket
      PocketColor.BLACK -> BlackPocket
    }
  val boxSize = if (isCompact) 32.dp else 36.dp
  Surface(
    color = bg,
    shape = CircleShape,
    border =
      BorderStroke(
        width = if (isHighlighted) 2.dp else 1.dp,
        color = if (isHighlighted) ChampagneGold else OutlineBright,
      ),
    modifier = Modifier.size(boxSize),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Text(
        text = pocket.displayLabel,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = Color.White,
      )
    }
  }
}

@Composable
private fun MiniMetric(label: String, value: String) {
  Column {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}
