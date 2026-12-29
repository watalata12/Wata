package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

/**
 * Dyslexia-friendly single-focus call card:
 * Displays ONLY ONE giant high-contrast number with zero math clutter.
 * All circular angle, Fourier, Markov, and speed math stays hidden under the hood.
 */
@Composable
fun NextSpinCallCard(
  snapshot: PredictionSnapshot,
  aiState: AiForecastState,
  @Suppress("UNUSED_PARAMETER") tacticianState: AstraTacticianState,
  physics: PhysicsTelemetrySnapshot,
  isWatcherRunning: Boolean,
  @Suppress("UNUSED_PARAMETER") lastHitPocketId: Int? = null,
  @Suppress("UNUSED_PARAMETER") onAskAiForecast: () -> Unit,
  onAiScanScreen: () -> Unit,
  onStartWatcher: () -> Unit,
  @Suppress("UNUSED_PARAMETER") onAskAstraQuestion: (String) -> Unit,
  @Suppress("UNUSED_PARAMETER") onDismissTactician: () -> Unit,
  onAddSpin: () -> Unit = {},
  onUndoSpin: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val hasSpins = snapshot.totalSpins > 0
  val readyForecast = (aiState as? AiForecastState.Ready)?.forecast
  val primaryPocketId =
    readyForecast?.primaryPocketId
      ?: snapshot.topPockets.firstOrNull { it.pocket.pocketId != snapshot.lastPocketId }?.pocket?.pocketId
      ?: snapshot.topPockets.firstOrNull()?.pocket?.pocketId
      ?: snapshot.recommendedCenter.pocketId
  val primaryPocket = WheelGeometry.pocketById(snapshot.wheelType, primaryPocketId)

  val isSpinning = physics.isSpinInMotion
  val isReading = aiState is AiForecastState.Loading

  val statusLabel =
    when {
      isReading -> "READING"
      !hasSpins -> "WAITING"
      isSpinning -> "SPINNING"
      else -> "READY"
    }
  val statusColor =
    when {
      isReading -> ChampagneGold
      !hasSpins -> MaterialTheme.colorScheme.onSurfaceVariant
      isSpinning -> ChampagneGold
      else -> EmeraldPrimary
    }

  val circleBg =
    if (!hasSpins) {
      MaterialTheme.colorScheme.surfaceContainerHighest
    } else {
      when (primaryPocket.color) {
        PocketColor.GREEN -> GreenZeroPocket
        PocketColor.RED -> CrimsonPocket
        PocketColor.BLACK -> BlackPocket
      }
    }

  val borderColor =
    when {
      isSpinning -> ChampagneGold
      hasSpins -> EmeraldPrimary
      else -> MaterialTheme.colorScheme.outline
    }

  Card(
    modifier = modifier.fillMaxWidth().testTag("next_spin_single_card"),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    border = BorderStroke(2.dp, borderColor),
    shape = MaterialTheme.shapes.extraLarge,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
      // Single plain-word status pill
      Surface(
        color = statusColor.copy(alpha = 0.18f),
        shape = CircleShape,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.6f)),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          if (isReading) {
            CircularProgressIndicator(
              modifier = Modifier.size(14.dp),
              strokeWidth = 2.dp,
              color = statusColor,
            )
          }
          Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelLarge.copy(
              fontWeight = FontWeight.ExtraBold,
              letterSpacing = 1.5.sp,
            ),
            color = statusColor,
            maxLines = 1,
          )
        }
      }

      // ONE giant high-contrast number — nothing else competing with it
      Surface(
        color = circleBg,
        shape = CircleShape,
        border = BorderStroke(5.dp, if (hasSpins) ChampagneGold else MaterialTheme.colorScheme.outline),
        modifier = Modifier.size(164.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Text(
            text = if (hasSpins) primaryPocket.displayLabel else "?",
            fontSize = 68.sp,
            fontWeight = FontWeight.Black,
            color = if (hasSpins) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
          )
        }
      }

      // Short color word OR simple prompt when empty
      Text(
        text =
          when {
            !hasSpins -> "Start Watch or add past hits"
            aiState is AiForecastState.Error -> aiState.message
            else -> primaryPocket.color.name
          },
        style = MaterialTheme.typography.titleLarge.copy(
          fontWeight = FontWeight.Bold,
          letterSpacing = 1.sp,
        ),
        color =
          when {
            aiState is AiForecastState.Error -> CrimsonAlert
            !hasSpins -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface
          },
        textAlign = TextAlign.Center,
        maxLines = 2,
      )

      Spacer(Modifier.height(2.dp))

      // Big, simple, clear action buttons (min 52dp tall)
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Button(
          onClick = if (isWatcherRunning) onAiScanScreen else onStartWatcher,
          contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
          modifier = Modifier.weight(1f).height(52.dp).testTag("next_call_primary_btn"),
        ) {
          Icon(
            imageVector = if (isWatcherRunning) Icons.Filled.Refresh else Icons.Filled.Visibility,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
          )
          Spacer(Modifier.width(8.dp))
          Text(
            text = if (isWatcherRunning) "Read" else "Start Watch",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
          )
        }

        FilledTonalButton(
          onClick = onAddSpin,
          contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
          modifier = Modifier.weight(1f).height(52.dp).testTag("ask_gemini_ai_btn"),
        ) {
          Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
            text = "Add Hit",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
          )
        }

        if (hasSpins) {
          IconButton(
            onClick = onUndoSpin,
            modifier = Modifier.size(52.dp).testTag("next_call_undo_btn"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.Undo,
              contentDescription = "Undo last hit",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }
  }
}
