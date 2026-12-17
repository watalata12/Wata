package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldPrimary
import com.example.watcher.ScanRegionPreset
import com.example.watcher.WatcherConfig
import com.example.watcher.WatcherDetectionMode
import com.example.watcher.WatcherRuntimeState

@Composable
fun DashboardAutoWatchBanner(
  watcherState: WatcherRuntimeState,
  watcherConfig: WatcherConfig,
  onStartWatcher: () -> Unit,
  onTogglePause: () -> Unit,
  onStopWatcher: () -> Unit,
  onOpenWatcherSettings: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val isRunning = watcherState.isRunning
  val borderColor =
    when {
      isRunning && !watcherState.isPaused -> EmeraldPrimary.copy(alpha = 0.7f)
      isRunning && watcherState.isPaused -> ChampagneGold.copy(alpha = 0.7f)
      else -> MaterialTheme.colorScheme.outline
    }

  Card(
    modifier = modifier.fillMaxWidth(),
    colors =
      CardDefaults.cardColors(
        containerColor =
          if (isRunning) MaterialTheme.colorScheme.surfaceContainerHigh
          else MaterialTheme.colorScheme.surface,
      ),
    border = BorderStroke(1.dp, borderColor),
    shape = MaterialTheme.shapes.medium,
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
          modifier = Modifier.weight(1f),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector = Icons.Filled.Radar,
            contentDescription = null,
            tint =
              when {
                isRunning && !watcherState.isPaused -> EmeraldPrimary
                isRunning -> ChampagneGold
                else -> MaterialTheme.colorScheme.primary
              },
          )
          Column {
            Text(
              text =
                when {
                  isRunning && watcherState.isPaused -> "Auto Watcher Paused"
                  isRunning -> "Watching Screen · ${watcherState.autoCaughtCount} caught"
                  else -> stringResource(R.string.auto_watcher_title)
                },
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text =
                if (isRunning) {
                  val last = watcherState.lastCaughtSpin?.displayLabel
                  if (last != null) {
                    "Last hit $last · ${watcherConfig.regionPreset.label} · ${watcherConfig.detectionMode.label}"
                  } else {
                    "${watcherConfig.regionPreset.label} · Scanning for numbers…"
                  }
                } else {
                  stringResource(R.string.auto_watcher_subtitle)
                },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        if (!isRunning) {
          OutlinedButton(
            onClick = onOpenWatcherSettings,
            modifier = Modifier.testTag("dashboard_watcher_config_btn"),
          ) {
            Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Setup")
          }
        }
      }

      if (!isRunning) {
        Button(
          onClick = onStartWatcher,
          modifier = Modifier.fillMaxWidth().testTag("dashboard_start_watcher_btn"),
        ) {
          Icon(Icons.Filled.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.start_auto_watch))
        }
      } else {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = onTogglePause,
            modifier = Modifier.weight(1f).testTag("dashboard_pause_watcher_btn"),
          ) {
            Icon(
              imageVector =
                if (watcherState.isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
              if (watcherState.isPaused) stringResource(R.string.resume_auto_watch)
              else stringResource(R.string.pause_auto_watch),
            )
          }
          OutlinedButton(
            onClick = onOpenWatcherSettings,
            modifier = Modifier.weight(1f).testTag("dashboard_watcher_tune_btn"),
          ) {
            Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Zone")
          }
          Button(
            onClick = onStopWatcher,
            colors =
              ButtonDefaults.buttonColors(
                containerColor = CrimsonAlert.copy(alpha = 0.2f),
                contentColor = CrimsonAlert,
              ),
            modifier = Modifier.weight(1f).testTag("dashboard_stop_watcher_btn"),
          ) {
            Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Stop")
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutoWatcherControlDeck(
  watcherState: WatcherRuntimeState,
  watcherConfig: WatcherConfig,
  onStartWatcher: () -> Unit,
  onTogglePause: () -> Unit,
  onStopWatcher: () -> Unit,
  onUndoLast: () -> Unit,
  onSelectRegion: (ScanRegionPreset) -> Unit,
  onSelectMode: (WatcherDetectionMode) -> Unit,
  onToggleFloatingHud: (Boolean) -> Unit,
  onRequestOverlayPermission: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Primary Run / Status Card
    Card(
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
      border =
        BorderStroke(
          1.dp,
          if (watcherState.isRunning) EmeraldPrimary.copy(alpha = 0.65f)
          else MaterialTheme.colorScheme.outline,
        ),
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
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.auto_watcher_title),
              style = MaterialTheme.typography.titleMedium,
            )
            Text(
              text = watcherState.statusMessage,
              style = MaterialTheme.typography.bodySmall,
              color =
                if (watcherState.isRunning) EmeraldPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Surface(
            color =
              if (watcherState.isRunning) EmeraldPrimary.copy(alpha = 0.16f)
              else MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.small,
          ) {
            Text(
              text =
                when {
                  watcherState.isRunning && watcherState.isPaused -> "PAUSED"
                  watcherState.isRunning -> "LIVE · ${watcherState.autoCaughtCount}"
                  else -> "IDLE"
                },
              style = MaterialTheme.typography.labelMedium,
              color =
                if (watcherState.isRunning && !watcherState.isPaused) EmeraldPrimary
                else ChampagneGold,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }

        if (watcherState.errorMessage != null) {
          Text(
            text = watcherState.errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = CrimsonAlert,
          )
        }

        if (!watcherState.isRunning) {
          Button(
            onClick = onStartWatcher,
            modifier = Modifier.fillMaxWidth().testTag("start_auto_watcher_btn"),
          ) {
            Icon(Icons.Filled.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.start_auto_watch))
          }
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            OutlinedButton(
              onClick = onTogglePause,
              modifier = Modifier.weight(1f).testTag("pause_auto_watcher_btn"),
            ) {
              Icon(
                imageVector =
                  if (watcherState.isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(Modifier.width(4.dp))
              Text(
                if (watcherState.isPaused) stringResource(R.string.resume_auto_watch)
                else stringResource(R.string.pause_auto_watch),
              )
            }
            OutlinedButton(
              onClick = onUndoLast,
              modifier = Modifier.weight(1f).testTag("undo_auto_watcher_btn"),
            ) {
              Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(4.dp))
              Text("Undo")
            }
            Button(
              onClick = onStopWatcher,
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = CrimsonAlert.copy(alpha = 0.2f),
                  contentColor = CrimsonAlert,
                ),
              modifier = Modifier.weight(1f).testTag("stop_auto_watcher_btn"),
            ) {
              Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(4.dp))
              Text("Stop")
            }
          }
        }

        if (watcherState.isRunning) {
          Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.small,
          ) {
            Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
              Text(
                text = "OCR FEED IN SCAN ZONE",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Spacer(Modifier.height(4.dp))
              val feed =
                if (watcherState.recentRecognizedLabels.isEmpty()) "No numbers spotted yet"
                else watcherState.recentRecognizedLabels.joinToString(" · ")
              Text(
                text = feed,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
      }
    }

    // Floating HUD Overlay Card
    Card(
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
      shape = MaterialTheme.shapes.medium,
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
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(Icons.Filled.Layers, contentDescription = null, tint = ChampagneGold)
            Column {
              Text(
                text = stringResource(R.string.floating_hud_title),
                style = MaterialTheme.typography.titleSmall,
              )
              Text(
                text =
                  if (watcherState.hasOverlayPermission) {
                    "Shows live predictions on top of any roulette app"
                  } else {
                    "Grant 'Display over other apps' to float predictions on screen"
                  },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
          Switch(
            checked = watcherConfig.showFloatingHud,
            onCheckedChange = onToggleFloatingHud,
            modifier = Modifier.testTag("floating_hud_switch"),
          )
        }

        if (!watcherState.hasOverlayPermission) {
          OutlinedButton(
            onClick = onRequestOverlayPermission,
            modifier = Modifier.fillMaxWidth().testTag("grant_overlay_btn"),
          ) {
            Text(stringResource(R.string.grant_overlay_permission))
          }
        }
      }
    }

    // Detection Mode & Scan Region Card
    Card(
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
      shape = MaterialTheme.shapes.medium,
    ) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = "Detection Mode",
          style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          WatcherDetectionMode.entries.forEach { mode ->
            FilterChip(
              selected = watcherConfig.detectionMode == mode,
              onClick = { onSelectMode(mode) },
              label = { Text(mode.label) },
              modifier = Modifier.testTag("watcher_mode_${mode.name.lowercase()}"),
            )
          }
        }
        Text(
          text = watcherConfig.detectionMode.description,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(4.dp))

        Text(
          text = "Screen Scan Zone",
          style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          ScanRegionPreset.entries.forEach { preset ->
            FilterChip(
              selected = watcherConfig.regionPreset == preset,
              onClick = { onSelectRegion(preset) },
              label = { Text(preset.label) },
              modifier = Modifier.testTag("watcher_region_${preset.name.lowercase()}"),
            )
          }
        }
      }
    }
  }
}
