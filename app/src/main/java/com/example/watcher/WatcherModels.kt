package com.example.watcher

import android.graphics.RectF
import com.example.ai.AiForecastState
import com.example.engine.PredictionSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ScanRegionPreset(
  val label: String,
  val topFraction: Float,
  val bottomFraction: Float,
  val leftFraction: Float,
  val rightFraction: Float,
) {
  TOP_BANNER("Top Banner", 0.04f, 0.30f, 0.04f, 0.96f),
  CENTER_ZONE("Center Result", 0.25f, 0.65f, 0.10f, 0.90f),
  BOTTOM_STRIP("Bottom Strip", 0.66f, 0.92f, 0.04f, 0.96f),
  FULL_SCREEN("Full Screen", 0.04f, 0.94f, 0.02f, 0.98f),
}

enum class WatcherDetectionMode(
  val label: String,
  val description: String,
) {
  RESULT_POPUP(
    "Winning Number",
    "Logs new winning numbers when they appear & stabilize on screen.",
  ),
  HISTORY_STRIP(
    "History Strip",
    "Watches a row of recent numbers & catches back-to-back repeats.",
  ),
}

data class WatcherConfig(
  val regionPreset: ScanRegionPreset = ScanRegionPreset.TOP_BANNER,
  val detectionMode: WatcherDetectionMode = WatcherDetectionMode.RESULT_POPUP,
  val showFloatingHud: Boolean = true,
  val autoPredictBeforeDrop: Boolean = true,
  val autoAiOnSpin: Boolean = true,
  val scanIntervalMs: Long = 700L,
)

data class AutoCaughtSpin(
  val pocketId: Int,
  val displayLabel: String,
  val timestampMs: Long,
)

data class WatcherRuntimeState(
  val isRunning: Boolean = false,
  val isPaused: Boolean = false,
  val isAppInForeground: Boolean = true,
  val hasOverlayPermission: Boolean = false,
  val autoCaughtCount: Int = 0,
  val lastCaughtSpin: AutoCaughtSpin? = null,
  val recentRecognizedLabels: List<String> = emptyList(),
  val statusMessage: String = "Ready to watch screen",
  val errorMessage: String? = null,
)

object ScreenWatcherBus {
  private val _config = MutableStateFlow(WatcherConfig())
  val config: StateFlow<WatcherConfig> = _config.asStateFlow()

  private val _state = MutableStateFlow(WatcherRuntimeState())
  val state: StateFlow<WatcherRuntimeState> = _state.asStateFlow()

  private val _latestPrediction = MutableStateFlow<PredictionSnapshot?>(null)
  val latestPrediction: StateFlow<PredictionSnapshot?> = _latestPrediction.asStateFlow()

  private val _aiState = MutableStateFlow<AiForecastState>(AiForecastState.Idle)
  val aiState: StateFlow<AiForecastState> = _aiState.asStateFlow()

  private val _physics = MutableStateFlow(PhysicsTelemetrySnapshot())
  val physics: StateFlow<PhysicsTelemetrySnapshot> = _physics.asStateFlow()

  @Volatile
  var hudExclusionRect: RectF? = null

  fun updateConfig(transform: (WatcherConfig) -> WatcherConfig) {
    _config.update(transform)
  }

  fun updateState(transform: (WatcherRuntimeState) -> WatcherRuntimeState) {
    _state.update(transform)
  }

  fun publishPrediction(snapshot: PredictionSnapshot?) {
    _latestPrediction.value = snapshot
  }

  fun publishAiState(state: AiForecastState) {
    _aiState.value = state
  }

  fun publishPhysics(telemetry: PhysicsTelemetrySnapshot) {
    _physics.value = telemetry
  }
}
