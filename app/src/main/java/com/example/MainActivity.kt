package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.WheelDatabase
import com.example.data.WheelRepository
import com.example.ui.AppTab
import com.example.ui.WheelUiState
import com.example.ui.WheelViewModel
import com.example.ui.components.SpinInputSheet
import com.example.ui.screens.AnalyticsScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LiveReaderScreen
import com.example.ui.screens.SessionsScreen
import com.example.ui.theme.WheelPulseTheme

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    val database = WheelDatabase.getInstance(applicationContext)
    val repository = WheelRepository(database.wheelDao())

    setContent {
      WheelPulseTheme {
        val viewModel: WheelViewModel =
          viewModel(factory = WheelViewModel.Factory(repository))
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()

        WheelPulseApp(
          uiState = uiState,
          onSelectTab = viewModel::selectTab,
          onOpenNumberPad = viewModel::openNumberPad,
          onToggleDirection = viewModel::toggleDirection,
          onSetWheelType = viewModel::setWheelType,
          onLogSpin = viewModel::logSpin,
          onUndoSpin = viewModel::undoLastSpin,
          onInspectPocket = viewModel::inspectPocket,
          onTapWheelZero = viewModel::tapWheelZeroPass,
          onTapBallLap = viewModel::tapBallLap,
          onToggleBallOpposite = viewModel::toggleBallOppositeRotor,
          onResetLive = viewModel::resetLiveReader,
          onCreateSession = viewModel::createSession,
          onSelectSession = viewModel::selectSession,
          onDeleteSession = viewModel::deleteSession,
          onClearSpins = viewModel::clearActiveSessionSpins,
          onRunCalibrationTest = viewModel::runCalibrationTest,
        )
      }
    }
  }
}

@Composable
fun WheelPulseApp(
  uiState: WheelUiState,
  onSelectTab: (AppTab) -> Unit,
  onOpenNumberPad: (Boolean) -> Unit,
  onToggleDirection: () -> Unit,
  onSetWheelType: (com.example.engine.WheelType) -> Unit,
  onLogSpin: (Int) -> Unit,
  onUndoSpin: () -> Unit,
  onInspectPocket: (Int?) -> Unit,
  onTapWheelZero: () -> Unit,
  onTapBallLap: () -> Unit,
  onToggleBallOpposite: () -> Unit,
  onResetLive: () -> Unit,
  onCreateSession: (String, com.example.engine.WheelType) -> Unit,
  onSelectSession: (Long) -> Unit,
  onDeleteSession: (Long) -> Unit,
  onClearSpins: () -> Unit,
  onRunCalibrationTest: (com.example.engine.WheelType, com.example.engine.CalibrationMode) -> Unit,
) {
  BackHandler(
    enabled =
      uiState.isNumberPadOpen ||
        uiState.inspectedPocket != null ||
        uiState.activeTab != AppTab.DASHBOARD
  ) {
    when {
      uiState.isNumberPadOpen -> onOpenNumberPad(false)
      uiState.inspectedPocket != null -> onInspectPocket(null)
      uiState.activeTab != AppTab.DASHBOARD -> onSelectTab(AppTab.DASHBOARD)
    }
  }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val useRail = maxWidth >= 600.dp

    Scaffold(
      modifier = Modifier.fillMaxSize(),
      containerColor = MaterialTheme.colorScheme.background,
      bottomBar = {
        if (!useRail) {
          NavigationBar(
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
          ) {
            AppTab.entries.forEach { tab ->
              val selected = uiState.activeTab == tab
              NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                  Icon(
                    imageVector = tabIcon(tab, selected),
                    contentDescription = tab.label,
                  )
                },
                label = { Text(tab.label) },
                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
              )
            }
          }
        }
      },
      floatingActionButton = {
        if (uiState.activeTab == AppTab.DASHBOARD || uiState.activeTab == AppTab.ANALYTICS) {
          ExtendedFloatingActionButton(
            onClick = { onOpenNumberPad(true) },
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.log_spin)) },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.testTag("fab_log_spin"),
          )
        }
      },
    ) { innerPadding ->
      Row(
        modifier = Modifier.fillMaxSize().padding(innerPadding),
      ) {
        if (useRail) {
          NavigationRail(
            modifier = Modifier.fillMaxHeight(),
            containerColor = MaterialTheme.colorScheme.surface,
          ) {
            AppTab.entries.forEach { tab ->
              val selected = uiState.activeTab == tab
              NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                  Icon(
                    imageVector = tabIcon(tab, selected),
                    contentDescription = tab.label,
                  )
                },
                label = { Text(tab.label) },
                modifier = Modifier.testTag("rail_tab_${tab.name.lowercase()}"),
              )
            }
          }
        }

        val contentModifier =
          Modifier.weight(1f).fillMaxHeight().padding(top = 8.dp)
        when (uiState.activeTab) {
          AppTab.DASHBOARD ->
            DashboardScreen(
              uiState = uiState,
              onOpenNumberPad = { onOpenNumberPad(true) },
              onToggleDirection = onToggleDirection,
              onToggleWheelType = onSetWheelType,
              onUndoSpin = onUndoSpin,
              onInspectPocket = onInspectPocket,
              onOpenLiveReader = { onSelectTab(AppTab.LIVE_READER) },
              onRunCalibrationTest = { mode ->
                onRunCalibrationTest(uiState.prediction.wheelType, mode)
              },
              modifier = contentModifier,
            )
          AppTab.LIVE_READER ->
            LiveReaderScreen(
              uiState = uiState,
              onTapWheelZero = onTapWheelZero,
              onTapBallLap = onTapBallLap,
              onToggleBallOpposite = onToggleBallOpposite,
              onResetLive = onResetLive,
              onLogPredictedPocket = { pocketId -> onLogSpin(pocketId) },
              onOpenNumberPad = { onOpenNumberPad(true) },
              modifier = contentModifier,
            )
          AppTab.ANALYTICS ->
            AnalyticsScreen(
              uiState = uiState,
              modifier = contentModifier,
            )
          AppTab.SESSIONS ->
            SessionsScreen(
              uiState = uiState,
              onCreateSession = onCreateSession,
              onSelectSession = onSelectSession,
              onDeleteSession = onDeleteSession,
              onClearActiveSpins = onClearSpins,
              onRunCalibrationTest = onRunCalibrationTest,
              modifier = contentModifier,
            )
        }
      }

      if (uiState.isNumberPadOpen) {
        SpinInputSheet(
          wheelType = uiState.prediction.wheelType,
          activeDirection = uiState.activeDirection,
          spinCount = uiState.spins.size,
          onToggleDirection = onToggleDirection,
          onLogSpin = onLogSpin,
          onUndoSpin = onUndoSpin,
          onDismiss = { onOpenNumberPad(false) },
        )
      }
    }
  }
}

private fun tabIcon(tab: AppTab, selected: Boolean) =
  when (tab) {
    AppTab.DASHBOARD -> if (selected) Icons.Filled.Dashboard else Icons.Outlined.Dashboard
    AppTab.LIVE_READER -> if (selected) Icons.Filled.Speed else Icons.Outlined.Speed
    AppTab.ANALYTICS -> if (selected) Icons.Filled.Analytics else Icons.Outlined.Analytics
    AppTab.SESSIONS -> if (selected) Icons.Filled.FolderCopy else Icons.Outlined.FolderCopy
  }
