package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.RotateLeft
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.PocketColor
import com.example.engine.SpinDirection
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import com.example.ui.theme.BlackPocket
import com.example.ui.theme.CrimsonPocket
import com.example.ui.theme.GreenZeroPocket
import com.example.ui.theme.OutlineBright

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpinInputSheet(
  wheelType: WheelType,
  activeDirection: SpinDirection,
  spinCount: Int,
  onToggleDirection: () -> Unit,
  onLogSpin: (Int) -> Unit,
  onUndoSpin: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surface,
  ) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .padding(horizontal = 16.dp)
          .navigationBarsPadding()
          .padding(bottom = 16.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column {
          Text(
            text = stringResource(R.string.log_spin_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = "${wheelType.label} · $spinCount spins logged",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          FilledTonalButton(
            onClick = onToggleDirection,
            modifier = Modifier.testTag("sheet_direction_toggle"),
          ) {
            Icon(
              imageVector =
                if (activeDirection == SpinDirection.CW) Icons.Filled.RotateRight
                else Icons.Filled.RotateLeft,
              contentDescription = stringResource(R.string.toggle_spin_direction),
            )
            Spacer(Modifier.width(4.dp))
            Text(activeDirection.name)
          }
          FilledTonalButton(
            onClick = onUndoSpin,
            enabled = spinCount > 0,
            modifier = Modifier.testTag("sheet_undo_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.Undo,
              contentDescription = stringResource(R.string.undo_spin),
            )
          }
        }
      }

      Spacer(Modifier.height(12.dp))

      // Zero / Double-Zero Row
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(
          onClick = { onLogSpin(0) },
          modifier = Modifier.weight(1f).height(48.dp).testTag("pad_pocket_0"),
          colors = ButtonDefaults.buttonColors(containerColor = GreenZeroPocket),
          shape = MaterialTheme.shapes.small,
        ) {
          Text("0", style = MaterialTheme.typography.titleMedium, color = Color.White)
        }
        if (wheelType == WheelType.AMERICAN) {
          Button(
            onClick = { onLogSpin(WheelGeometry.DOUBLE_ZERO_ID) },
            modifier = Modifier.weight(1f).height(48.dp).testTag("pad_pocket_00"),
            colors = ButtonDefaults.buttonColors(containerColor = GreenZeroPocket),
            shape = MaterialTheme.shapes.small,
          ) {
            Text("00", style = MaterialTheme.typography.titleMedium, color = Color.White)
          }
        }
      }

      Spacer(Modifier.height(8.dp))

      // 1..36 authentic 3-column felt layout
      val numbers = (1..36).toList()
      LazyVerticalGrid(
        columns = GridCells.Fixed(6),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(bottom = 8.dp),
        modifier = Modifier.fillMaxWidth().height(340.dp),
      ) {
        items(numbers) { num ->
          val color =
            when (WheelGeometry.colorForId(num)) {
              PocketColor.RED -> CrimsonPocket
              PocketColor.BLACK -> BlackPocket
              PocketColor.GREEN -> GreenZeroPocket
            }
          Surface(
            onClick = { onLogSpin(num) },
            modifier = Modifier.height(50.dp).testTag("pad_pocket_$num"),
            color = color,
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, OutlineBright.copy(alpha = 0.65f)),
          ) {
            Column(
              verticalArrangement = Arrangement.Center,
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Text(
                text = num.toString(),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
              )
            }
          }
        }
      }
    }
  }
}
