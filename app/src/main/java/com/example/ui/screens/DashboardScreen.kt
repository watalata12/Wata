package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RotateLeft
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.CalibrationMode
import com.example.engine.PocketColor
import com.example.engine.PocketInfo
import com.example.engine.SpinDirection
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import com.example.ui.WheelUiState
import com.example.ui.components.DashboardAutoWatchBanner
import com.example.ui.components.NextSpinCallCard
import com.example.ui.theme.BlackPocket
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonPocket
import com.example.ui.theme.GreenZeroPocket
import com.example.ui.theme.OutlineBright

/**
 * Calm, dyslexia-friendly main Dashboard:
 * Shows ONLY ONE giant number prediction at the top, clean Watch controls, and an optional
 * collapsed "Past hits" toggle. All math formulas, top-5 lists, charts, and angles stay tucked
 * inside the Analytics tab so nothing competes with the 1 number call.
 */
@Composable
fun DashboardScreen(
  uiState: WheelUiState,
  onOpenNumberPad: () -> Unit,
  onToggleDirection: () -> Unit,
  onToggleWheelType: (WheelType) -> Unit,
  onUndoSpin: () -> Unit,
  @Suppress("UNUSED_PARAMETER") onInspectPocket: (Int?) -> Unit,
  onOpenLiveReader: () -> Unit,
  @Suppress("UNUSED_PARAMETER") onRunCalibrationTest: (CalibrationMode) -> Unit,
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
  var showPastHits by rememberSaveable { mutableStateOf(false) }

  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
      modifier = Modifier.fillMaxSize().widthIn(max = 560.dp),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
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

      // 1. Minimal Header (App Name + EU/US + CW/CCW only)
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onBackground,
          )

          Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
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

      // 2. Giant SINGLE-NUMBER Call Card (zero math clutter)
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
          onAddSpin = onOpenNumberPad,
          onUndoSpin = onUndoSpin,
        )
      }

      // 3. Clean Auto-Watch Bar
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

      // 4. Optional collapsed Past Hits drawer (keeps Dashboard clean & distraction-free by default)
      if (uiState.spins.isNotEmpty()) {
        item {
          Card(
            onClick = { showPastHits = !showPastHits },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().testTag("toggle_past_hits_drawer"),
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "Past hits",
                  style = MaterialTheme.typography.titleSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                  imageVector = if (showPastHits) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                  contentDescription = if (showPastHits) "Hide past hits" else "Show past hits",
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }

              AnimatedVisibility(visible = showPastHits) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                  LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    items(uiState.spins.reversed().withIndex().toList()) { (idx, spin) ->
                      val pocket = WheelGeometry.pocketById(snapshot.wheelType, spin.pocketId)
                      PocketBadge(
                        pocket = pocket,
                        isCompact = true,
                        isHighlighted = idx == 0,
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }

      item { Spacer(Modifier.height(72.dp)) }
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
  val boxSize = if (isCompact) 34.dp else 40.dp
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
