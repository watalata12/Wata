package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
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
import com.example.watcher.ScanRegionPreset
import com.example.watcher.ScreenWatcherBus
import com.example.watcher.ScreenWatcherService
import com.example.watcher.WatcherDetectionMode

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    configureAppCheck(this, intent)
    enableEdgeToEdge()

    val database = WheelDatabase.getInstance(applicationContext)
    val repository = WheelRepository(database.wheelDao())

    setContent {
      WheelPulseTheme {
        val viewModel: WheelViewModel =
          viewModel(factory = WheelViewModel.Factory(repository))
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current

        val projectionLauncher =
          rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
          ) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
              val serviceIntent =
                ScreenWatcherService.buildStartIntent(
                  context = context,
                  resultCode = result.resultCode,
                  data = result.data!!,
                )
              ContextCompat.startForegroundService(context, serviceIntent)
            } else {
              ScreenWatcherBus.updateState {
                it.copy(errorMessage = "Screen capture permission is required to watch numbers.")
              }
            }
          }

        val launchScreenCapturePrompt = {
          val manager = context.getSystemService(MediaProjectionManager::class.java)
          projectionLauncher.launch(manager.createScreenCaptureIntent())
        }

        val notifPermissionLauncher =
          rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
          ) { _ ->
            launchScreenCapturePrompt()
          }

        val startAutoWatcher = {
          if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
              ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
              ) != PackageManager.PERMISSION_GRANTED
          ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
          } else {
            launchScreenCapturePrompt()
          }
        }

        val requestOverlayPermission = {
          val intent =
            Intent(
              Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
              Uri.parse("package:${context.packageName}"),
            )
          context.startActivity(intent)
        }

        LaunchedEffect(Unit) {
          viewModel.refreshOverlayPermission(Settings.canDrawOverlays(context))
        }

        DisposableEffect(lifecycleOwner) {
          val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
              val canDraw = Settings.canDrawOverlays(context)
              viewModel.refreshOverlayPermission(canDraw)
              if (ScreenWatcherBus.state.value.isRunning) {
                context.startService(
                  Intent(context, ScreenWatcherService::class.java).apply {
                    action = ScreenWatcherService.ACTION_REFRESH_HUD
                  }
                )
              }
            }
          }
          lifecycleOwner.lifecycle.addObserver(observer)
          onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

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
          onStartAutoWatcher = startAutoWatcher,
          onToggleWatcherPause = {
            context.startService(ScreenWatcherService.buildTogglePauseIntent(context))
          },
          onStopAutoWatcher = {
            context.startService(ScreenWatcherService.buildStopIntent(context))
          },
          onSelectScanRegion = viewModel::setScanRegionPreset,
          onSelectDetectionMode = viewModel::setWatcherDetectionMode,
          onToggleFloatingHud = { enabled ->
            if (enabled && !Settings.canDrawOverlays(context)) {
              requestOverlayPermission()
            }
            viewModel.setFloatingHudEnabled(enabled)
          },
          onRequestOverlayPermission = requestOverlayPermission,
          onAskAiForecast = viewModel::requestAiForecast,
          onAiScanScreen = {
            context.startService(ScreenWatcherService.buildAiScanIntent(context))
          },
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
  onStartAutoWatcher: () -> Unit,
  onToggleWatcherPause: () -> Unit,
  onStopAutoWatcher: () -> Unit,
  onSelectScanRegion: (ScanRegionPreset) -> Unit,
  onSelectDetectionMode: (WatcherDetectionMode) -> Unit,
  onToggleFloatingHud: (Boolean) -> Unit,
  onRequestOverlayPermission: () -> Unit,
  onAskAiForecast: () -> Unit,
  onAiScanScreen: () -> Unit,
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
              onStartAutoWatcher = onStartAutoWatcher,
              onToggleWatcherPause = onToggleWatcherPause,
              onStopAutoWatcher = onStopAutoWatcher,
              onAskAiForecast = onAskAiForecast,
              onAiScanScreen = onAiScanScreen,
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
              onStartAutoWatcher = onStartAutoWatcher,
              onToggleWatcherPause = onToggleWatcherPause,
              onStopAutoWatcher = onStopAutoWatcher,
              onUndoLastSpin = onUndoSpin,
              onSelectScanRegion = onSelectScanRegion,
              onSelectDetectionMode = onSelectDetectionMode,
              onToggleFloatingHud = onToggleFloatingHud,
              onRequestOverlayPermission = onRequestOverlayPermission,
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
