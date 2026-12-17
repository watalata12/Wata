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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SportsScore
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.WheelGeometry
import com.example.ui.WheelUiState
import com.example.ui.components.AutoWatcherControlDeck
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.EmeraldPrimary
import com.example.watcher.ScanRegionPreset
import com.example.watcher.WatcherDetectionMode
import kotlin.math.roundToInt

@Composable
fun LiveReaderScreen(
  uiState: WheelUiState,
  onTapWheelZero: () -> Unit,
  onTapBallLap: () -> Unit,
  onToggleBallOpposite: () -> Unit,
  onResetLive: () -> Unit,
  onLogPredictedPocket: (Int) -> Unit,
  onOpenNumberPad: () -> Unit,
  onStartAutoWatcher: () -> Unit,
  onToggleWatcherPause: () -> Unit,
  onStopAutoWatcher: () -> Unit,
  onUndoLastSpin: () -> Unit,
  onSelectScanRegion: (ScanRegionPreset) -> Unit,
  onSelectDetectionMode: (WatcherDetectionMode) -> Unit,
  onToggleFloatingHud: (Boolean) -> Unit,
  onToggleAutoPredictBeforeDrop: (Boolean) -> Unit,
  onToggleAutoAiOnSpin: (Boolean) -> Unit,
  onRequestOverlayPermission: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val live = uiState.liveReader
  val estimate = live.estimate
  val snapshot = uiState.prediction
  var isAutoWatchMode by rememberSaveable { mutableStateOf(true) }

  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
      modifier = Modifier.fillMaxSize().widthIn(max = 720.dp),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column {
            Text(
              text = stringResource(R.string.live_reader_title),
              style = MaterialTheme.typography.headlineMedium,
            )
            Text(
              text = stringResource(R.string.live_reader_subtitle),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          OutlinedButton(
            onClick = onResetLive,
            modifier = Modifier.testTag("reset_live_reader_btn"),
          ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.reset))
          }
        }
      }

      item {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
          SegmentedButton(
            selected = isAutoWatchMode,
            onClick = { isAutoWatchMode = true },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            modifier = Modifier.testTag("mode_tab_auto_watch"),
          ) {
            Text("Auto Screen Watch")
          }
          SegmentedButton(
            selected = !isAutoWatchMode,
            onClick = { isAutoWatchMode = false },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            modifier = Modifier.testTag("mode_tab_rotor_tap"),
          ) {
            Text("Rotor / Ball Tap")
          }
        }
      }

      if (isAutoWatchMode) {
        item {
          AutoWatcherControlDeck(
            watcherState = uiState.watcherState,
            watcherConfig = uiState.watcherConfig,
            physics = uiState.physics,
            onStartWatcher = onStartAutoWatcher,
            onTogglePause = onToggleWatcherPause,
            onStopWatcher = onStopAutoWatcher,
            onUndoLast = onUndoLastSpin,
            onSelectRegion = onSelectScanRegion,
            onSelectMode = onSelectDetectionMode,
            onToggleFloatingHud = onToggleFloatingHud,
            onToggleAutoPredictBeforeDrop = onToggleAutoPredictBeforeDrop,
            onToggleAutoAiOnSpin = onToggleAutoAiOnSpin,
            onRequestOverlayPermission = onRequestOverlayPermission,
          )
        }
      } else {
        // Live Kinematics Prediction Card
        item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border =
            BorderStroke(
              1.dp,
              if (estimate != null) ChampagneGold.copy(alpha = 0.65f)
              else MaterialTheme.colorScheme.outline,
            ),
          shape = MaterialTheme.shapes.large,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            if (estimate == null) {
              Text(
                text = "Tap Rotor 0-Pass (2+) & Ball Lap (3+) in real time",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text =
                  "1. Tap 'Wheel 0-Pass' each time green 0 passes your reference deflector.\n" +
                    "2. Tap 'Ball Lap' each time the orbiting ball passes the same reference.\n" +
                    "3. The kinematics solver fuses angular velocity, ball deceleration, and wheel bias into a real-time drop-zone call.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else {
              val predictedPocket =
                WheelGeometry.pocketAtIndex(
                  snapshot.wheelType,
                  estimate.predictedWheelIndex.roundToInt(),
                )
              val liveNeighbors =
                WheelGeometry.neighbors(snapshot.wheelType, predictedPocket.pocketId, radius = 2)

              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column {
                  Text(
                    text = "PREDICTED DROP CENTER",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary,
                  )
                  Spacer(Modifier.height(6.dp))
                  Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    liveNeighbors.forEach { nb ->
                      PocketBadge(
                        pocket = nb,
                        isHighlighted = nb.pocketId == predictedPocket.pocketId,
                      )
                    }
                  }
                }
                Column(horizontalAlignment = Alignment.End) {
                  Text(
                    text = String.format("%.1fs", estimate.estimatedDropSec),
                    style = MaterialTheme.typography.displaySmall,
                    color =
                      if (estimate.estimatedDropSec <= 2.5) ChampagneGold
                      else EmeraldPrimary,
                  )
                  Text(
                    text = "TO BALL DROP",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }

              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                TelemetryPill("Wheel RPM", String.format("%.1f", estimate.wheelRpm))
                TelemetryPill("Ball RPM", String.format("%.1f", estimate.ballRpm))
                TelemetryPill("Decel", String.format("-%.1f/s", estimate.ballDecelRpmPerSec))
                TelemetryPill("Conf", String.format("%.0f%%", estimate.confidence * 100))
              }

              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                FilledTonalButton(
                  onClick = { onLogPredictedPocket(predictedPocket.pocketId) },
                  modifier = Modifier.weight(1f).testTag("log_predicted_outcome_btn"),
                ) {
                  Icon(Icons.Filled.SportsScore, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text("Hit ${predictedPocket.displayLabel}")
                }
                OutlinedButton(
                  onClick = onOpenNumberPad,
                  modifier = Modifier.weight(1f).testTag("live_log_actual_btn"),
                ) {
                  Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text(stringResource(R.string.log_actual_spin))
                }
              }
            }
          }
        }
      }

      // Ergonomic Dual Optical Tap Pads
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Button(
            onClick = onTapWheelZero,
            modifier = Modifier.weight(1f).height(156.dp).testTag("tap_wheel_zero_btn"),
            shape = MaterialTheme.shapes.large,
            colors =
              ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
              ),
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(Icons.Filled.Timer, contentDescription = null, modifier = Modifier.size(30.dp))
              Text(
                text = "WHEEL 0-PASS",
                style = MaterialTheme.typography.titleMedium,
              )
              Text(
                text = "${live.wheelZeroTapsMs.size} taps",
                style = MaterialTheme.typography.labelMedium,
              )
            }
          }

          Button(
            onClick = onTapBallLap,
            modifier = Modifier.weight(1f).height(156.dp).testTag("tap_ball_lap_btn"),
            shape = MaterialTheme.shapes.large,
            colors =
              ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
              ),
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(Icons.Filled.Timer, contentDescription = null, modifier = Modifier.size(30.dp))
              Text(
                text = "BALL LAP",
                style = MaterialTheme.typography.titleMedium,
              )
              Text(
                text = "${live.ballLapTapsMs.size} taps",
                style = MaterialTheme.typography.labelMedium,
              )
            }
          }
        }
      }

      // Spin Configuration
      item {
        Surface(
          color = MaterialTheme.colorScheme.surface,
          shape = MaterialTheme.shapes.medium,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Ball Orbits Opposite Rotor",
                style = MaterialTheme.typography.titleSmall,
              )
              Text(
                text = "Standard casino spin (ball CCW vs wheel CW)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = live.ballOppositeRotor,
              onCheckedChange = { onToggleBallOpposite() },
              modifier = Modifier.testTag("ball_opposite_switch"),
            )
          }
        }
      }
      }

      item { Spacer(Modifier.height(24.dp)) }
    }
  }
}

@Composable
private fun TelemetryPill(label: String, value: String) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    shape = MaterialTheme.shapes.small,
  ) {
    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = value,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
  }
}
