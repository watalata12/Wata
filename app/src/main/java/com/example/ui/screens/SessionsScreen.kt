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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.CalibrationMode
import com.example.engine.WheelGeometry
import com.example.engine.WheelType
import com.example.ui.WheelUiState
import com.example.ui.theme.EmeraldPrimary

@Composable
fun SessionsScreen(
  uiState: WheelUiState,
  userEmail: String?,
  onSignOut: () -> Unit,
  onCreateSession: (String, WheelType) -> Unit,
  onSelectSession: (String) -> Unit,
  onDeleteSession: (String) -> Unit,
  onClearActiveSpins: () -> Unit,
  onRunCalibrationTest: (WheelType, CalibrationMode) -> Unit,
  modifier: Modifier = Modifier,
) {
  var newName by remember { mutableStateOf("") }
  var selectedWheelType by remember { mutableStateOf(uiState.prediction.wheelType) }

  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
      modifier = Modifier.fillMaxSize().widthIn(max = 720.dp),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Text(
          text = stringResource(R.string.sessions_title),
          style = MaterialTheme.typography.headlineMedium,
        )
      }

      // Firebase Cloud Sync & Account Card
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, EmeraldPrimary.copy(alpha = 0.45f)),
          shape = MaterialTheme.shapes.medium,
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.CloudDone,
                contentDescription = null,
                tint = EmeraldPrimary,
              )
              Column {
                Text(
                  text = "Firebase Cloud Sync Active",
                  style = MaterialTheme.typography.titleSmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text = userEmail ?: "Google Account Connected",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
            OutlinedButton(
              onClick = onSignOut,
              modifier = Modifier.testTag("sign_out_btn"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.Logout,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
              )
              Spacer(Modifier.width(6.dp))
              Text(
                text = "Sign Out",
                maxLines = 1,
                softWrap = false,
              )
            }
          }
        }
      }

      // Create New Wheel Profile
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
            Text("New Wheel Profile", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
              value = newName,
              onValueChange = { newName = it },
              label = { Text("Table / Wheel Name") },
              placeholder = { Text("e.g. Salon Privé Table 3") },
              singleLine = true,
              modifier = Modifier.fillMaxWidth().testTag("new_session_name_input"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              WheelType.entries.forEach { wt ->
                FilterChip(
                  selected = selectedWheelType == wt,
                  onClick = { selectedWheelType = wt },
                  label = { Text(wt.label) },
                  modifier = Modifier.testTag("new_session_type_${wt.name}"),
                )
              }
            }
            Button(
              onClick = {
                onCreateSession(
                  newName.ifBlank { "Wheel ${uiState.sessions.size + 1}" },
                  selectedWheelType,
                )
                newName = ""
              },
              modifier = Modifier.fillMaxWidth().testTag("create_session_btn"),
            ) {
              Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text("Create & Switch Session")
            }
          }
        }
      }

      // Calibration & Simulation Test Mode
      item {
        Card(
          colors =
            CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)),
          shape = MaterialTheme.shapes.medium,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Science,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
              )
              Text("Simulation Test Mode", style = MaterialTheme.typography.titleMedium)
            }
            Text(
              text =
                "Generate an explicitly tagged 90-spin test dataset to benchmark Chi-Square bias detection and Markov dealer-signature tracking.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedButton(
                onClick = {
                  onRunCalibrationTest(selectedWheelType, CalibrationMode.PHYSICAL_TILT_SECTOR)
                },
                modifier = Modifier.weight(1f).testTag("sim_tilt_btn"),
              ) {
                Text("Tilted Rotor (90)")
              }
              OutlinedButton(
                onClick = {
                  onRunCalibrationTest(selectedWheelType, CalibrationMode.DEALER_SIGNATURE)
                },
                modifier = Modifier.weight(1f).testTag("sim_dealer_btn"),
              ) {
                Text("Dealer Sig (90)")
              }
            }
          }
        }
      }

      // Saved Wheel Sessions List
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Saved Wheel Profiles", style = MaterialTheme.typography.titleMedium)
          if (uiState.spins.isNotEmpty()) {
            OutlinedButton(
              onClick = onClearActiveSpins,
              modifier = Modifier.testTag("clear_spins_btn"),
            ) {
              Text("Clear Active Spins")
            }
          }
        }
      }

      items(uiState.sessions, key = { it.id }) { session ->
        val isCurrent = session.id == uiState.activeSession?.id
        Surface(
          onClick = { onSelectSession(session.id) },
          color =
            if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
            else MaterialTheme.colorScheme.surface,
          shape = MaterialTheme.shapes.medium,
          border =
            BorderStroke(
              1.dp,
              if (isCurrent) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.outline,
            ),
          modifier = Modifier.fillMaxWidth().testTag("session_card_${session.id}"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              if (isCurrent) {
                Icon(
                  imageVector = Icons.Filled.CheckCircle,
                  contentDescription = stringResource(R.string.active_session),
                  tint = MaterialTheme.colorScheme.primary,
                )
              }
              Column {
                Text(session.name, style = MaterialTheme.typography.titleSmall)
                Text(
                  text = session.wheelType.label,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            if (uiState.sessions.size > 1) {
              IconButton(
                onClick = { onDeleteSession(session.id) },
                modifier = Modifier.testTag("delete_session_${session.id}"),
              ) {
                Icon(
                  imageVector = Icons.Filled.DeleteOutline,
                  contentDescription = stringResource(R.string.delete_session),
                )
              }
            }
          }
        }
      }

      // Spin Log Timeline
      if (uiState.spins.isNotEmpty()) {
        item {
          Spacer(Modifier.height(4.dp))
          Text(
            text = "Recent Spin Log (${uiState.spins.size} total)",
            style = MaterialTheme.typography.titleMedium,
          )
        }
        items(uiState.spins.takeLast(20).reversed()) { spin ->
          val pocket = WheelGeometry.pocketById(uiState.prediction.wheelType, spin.pocketId)
          Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                PocketBadge(pocket = pocket, isCompact = true)
                Text(
                  text = "Pocket ${pocket.displayLabel} · ${spin.direction.label}",
                  style = MaterialTheme.typography.bodyMedium,
                )
              }
              if (spin.wheelRpm != null) {
                Text(
                  text = String.format("%.1f RPM", spin.wheelRpm),
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
            }
          }
        }
      }

      item { Spacer(Modifier.height(48.dp)) }
    }
  }
}
