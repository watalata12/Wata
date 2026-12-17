package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.ai.AiForecastState
import com.example.ai.GeminiPredictorRepository
import com.example.data.WheelRepository
import com.example.data.WheelSessionSummary
import com.example.engine.CalibrationMode
import com.example.engine.LiveKinematicsCalculator
import com.example.engine.LiveKinematicsEstimate
import com.example.engine.PocketPrediction
import com.example.engine.PredictionSnapshot
import com.example.engine.RoulettePredictorEngine
import com.example.engine.SpinDirection
import com.example.engine.SpinObservation
import com.example.engine.WheelType
import com.example.watcher.PhysicsTelemetrySnapshot
import com.example.watcher.ScanRegionPreset
import com.example.watcher.ScreenWatcherBus
import com.example.watcher.WatcherConfig
import com.example.watcher.WatcherDetectionMode
import com.example.watcher.WatcherRuntimeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppTab(val label: String) {
  DASHBOARD("Dashboard"),
  LIVE_READER("Live Reader"),
  ANALYTICS("Analytics"),
  SESSIONS("Sessions"),
}

data class LiveReaderState(
  val wheelZeroTapsMs: List<Long> = emptyList(),
  val ballLapTapsMs: List<Long> = emptyList(),
  val ballOppositeRotor: Boolean = true,
  val estimate: LiveKinematicsEstimate? = null,
  val isTrackingActive: Boolean = false,
  val lastUpdatedMs: Long = 0L,
)

data class WheelUiState(
  val activeTab: AppTab = AppTab.DASHBOARD,
  val sessions: List<WheelSessionSummary> = emptyList(),
  val activeSession: WheelSessionSummary? = null,
  val spins: List<SpinObservation> = emptyList(),
  val activeDirection: SpinDirection = SpinDirection.CW,
  val prediction: PredictionSnapshot =
    RoulettePredictorEngine.analyze(WheelType.EUROPEAN, emptyList()),
  val liveReader: LiveReaderState = LiveReaderState(),
  val isNumberPadOpen: Boolean = false,
  val inspectedPocket: PocketPrediction? = null,
  val isLoading: Boolean = true,
  val watcherState: WatcherRuntimeState = WatcherRuntimeState(),
  val watcherConfig: WatcherConfig = WatcherConfig(),
  val aiForecastState: AiForecastState = AiForecastState.Idle,
  val physics: PhysicsTelemetrySnapshot = PhysicsTelemetrySnapshot(),
)

class WheelViewModel(private val repository: WheelRepository) : ViewModel() {

  private val selectedTab = MutableStateFlow(AppTab.DASHBOARD)
  private val activeDirection = MutableStateFlow(SpinDirection.CW)
  private val liveReaderState = MutableStateFlow(LiveReaderState())
  private val isNumberPadOpen = MutableStateFlow(false)
  private val inspectedPocketId = MutableStateFlow<Int?>(null)
  private val isInitialized = MutableStateFlow(false)

  private var liveTickerJob: Job? = null

  init {
    viewModelScope.launch {
      repository.ensureActiveSession()
      isInitialized.value = true
    }
  }

  private val telemetryBundle =
    combine(
      repository.sessions,
      repository.activeSession,
      repository.activeSpins,
      activeDirection,
      liveReaderState,
    ) { sessions, active, spins, dir, live ->
      TelemetryBundle(sessions, active, spins, dir, live)
    }

  private val watcherBundle =
    combine(
      ScreenWatcherBus.state,
      ScreenWatcherBus.config,
      ScreenWatcherBus.aiState,
      ScreenWatcherBus.physics,
    ) { wState, wConfig, aiState, physics ->
      WatcherBundle(wState, wConfig, aiState, physics)
    }

  private val uiControlsBundle =
    combine(
      selectedTab,
      isNumberPadOpen,
      inspectedPocketId,
      isInitialized,
      watcherBundle,
    ) { tab, padOpen, inspectedId, initialized, wb ->
      UiControlsBundle(tab, padOpen, inspectedId, initialized, wb.state, wb.config, wb.aiState, wb.physics)
    }

  val uiState: StateFlow<WheelUiState> =
    combine(telemetryBundle, uiControlsBundle) { bundle, controls ->
      val wheelType = bundle.activeSession?.wheelType ?: WheelType.EUROPEAN
      val snapshot =
        withContext(Dispatchers.Default) {
          RoulettePredictorEngine.analyze(
            wheelType = wheelType,
            spins = bundle.spins,
            activeDirection = bundle.direction,
            liveKinematics = bundle.liveReader.estimate,
            includeWalkForward = true,
          )
        }
      ScreenWatcherBus.publishPrediction(snapshot)
      val inspected =
        controls.inspectedPocketId?.let { id ->
          snapshot.pocketPredictionsByIndex.firstOrNull { it.pocket.pocketId == id }
        }
      WheelUiState(
        activeTab = controls.tab,
        sessions = bundle.sessions,
        activeSession = bundle.activeSession,
        spins = bundle.spins,
        activeDirection = bundle.direction,
        prediction = snapshot,
        liveReader = bundle.liveReader,
        isNumberPadOpen = controls.isNumberPadOpen,
        inspectedPocket = inspected,
        isLoading = !controls.isInitialized,
        watcherState = controls.watcherState,
        watcherConfig = controls.watcherConfig,
        aiForecastState = controls.aiForecastState,
        physics = controls.physics,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5000),
      initialValue = WheelUiState(),
    )

  fun selectTab(tab: AppTab) {
    selectedTab.value = tab
  }

  fun toggleDirection() {
    activeDirection.update { if (it == SpinDirection.CW) SpinDirection.CCW else SpinDirection.CW }
  }

  fun setDirection(direction: SpinDirection) {
    activeDirection.value = direction
  }

  fun openNumberPad(open: Boolean) {
    isNumberPadOpen.value = open
  }

  fun inspectPocket(pocketId: Int?) {
    inspectedPocketId.value = pocketId
  }

  fun logSpin(pocketId: Int) {
    val sessionId = uiState.value.activeSession?.id ?: return
    val dir = activeDirection.value
    val live = liveReaderState.value.estimate
    viewModelScope.launch {
      repository.logSpin(
        sessionId = sessionId,
        pocketId = pocketId,
        direction = dir,
        wheelRpm = live?.wheelRpm,
        ballLapMs = live?.let { 60_000.0 / it.ballRpm },
      )
    }
  }

  fun undoLastSpin() {
    val sessionId = uiState.value.activeSession?.id ?: return
    viewModelScope.launch { repository.undoLastSpin(sessionId) }
  }

  fun clearActiveSessionSpins() {
    val sessionId = uiState.value.activeSession?.id ?: return
    viewModelScope.launch { repository.clearSpins(sessionId) }
  }

  fun setWheelType(wheelType: WheelType) {
    val sessionId = uiState.value.activeSession?.id ?: return
    viewModelScope.launch { repository.updateActiveWheelType(sessionId, wheelType) }
  }

  fun createSession(name: String, wheelType: WheelType) {
    viewModelScope.launch {
      repository.createSession(name, wheelType)
      selectedTab.value = AppTab.DASHBOARD
    }
  }

  fun selectSession(sessionId: Long) {
    viewModelScope.launch {
      repository.selectSession(sessionId)
      selectedTab.value = AppTab.DASHBOARD
    }
  }

  fun deleteSession(sessionId: Long) {
    viewModelScope.launch { repository.deleteSession(sessionId) }
  }

  fun runCalibrationTest(wheelType: WheelType, mode: CalibrationMode) {
    viewModelScope.launch {
      repository.createCalibrationTestSession(wheelType, mode, spinCount = 90)
      selectedTab.value = AppTab.DASHBOARD
    }
  }

  // --- Gemini AI Next-Spin Forecast ---

  private var aiJob: Job? = null

  fun requestAiForecast() {
    if (aiJob?.isActive == true) return
    val current = uiState.value
    aiJob =
      viewModelScope.launch {
        ScreenWatcherBus.publishAiState(AiForecastState.Loading)
        try {
          val forecast =
            GeminiPredictorRepository.predictNextSpin(
              snapshot = current.prediction,
              recentSpins = current.spins,
              physics = current.physics,
            )
          ScreenWatcherBus.publishAiState(AiForecastState.Ready(forecast))
        } catch (e: TimeoutCancellationException) {
          Log.e("WheelViewModel", "Gemini AI forecast timed out", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error("Gemini AI timed out. Please try again.")
          )
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.e("WheelViewModel", "Gemini AI forecast failed", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error(e.localizedMessage ?: "Gemini AI failed.")
          )
        }
      }
  }

  // --- Automated Screen Watcher Config ---

  fun setScanRegionPreset(preset: ScanRegionPreset) {
    ScreenWatcherBus.updateConfig { it.copy(regionPreset = preset) }
  }

  fun setWatcherDetectionMode(mode: WatcherDetectionMode) {
    ScreenWatcherBus.updateConfig { it.copy(detectionMode = mode) }
  }

  fun setFloatingHudEnabled(enabled: Boolean) {
    ScreenWatcherBus.updateConfig { it.copy(showFloatingHud = enabled) }
  }

  fun refreshOverlayPermission(hasPermission: Boolean) {
    ScreenWatcherBus.updateState { it.copy(hasOverlayPermission = hasPermission) }
  }

  // --- Live Optical / Manual Tapper Kinematics ---

  fun tapWheelZeroPass() {
    val now = System.currentTimeMillis()
    val pocketCount = uiState.value.prediction.wheelType.pocketCount
    liveReaderState.update { state ->
      val updatedTaps = (state.wheelZeroTapsMs + now).takeLast(6)
      val est =
        LiveKinematicsCalculator.estimate(
          wheelZeroTapTimesMs = updatedTaps,
          ballLapTapTimesMs = state.ballLapTapsMs,
          pocketCount = pocketCount,
          ballOppositeRotor = state.ballOppositeRotor,
          nowMs = now,
        )
      state.copy(
        wheelZeroTapsMs = updatedTaps,
        estimate = est,
        isTrackingActive = true,
        lastUpdatedMs = now,
      )
    }
    ensureLiveTicker()
  }

  fun tapBallLap() {
    val now = System.currentTimeMillis()
    val pocketCount = uiState.value.prediction.wheelType.pocketCount
    liveReaderState.update { state ->
      val updatedTaps = (state.ballLapTapsMs + now).takeLast(8)
      val est =
        LiveKinematicsCalculator.estimate(
          wheelZeroTapTimesMs = state.wheelZeroTapsMs,
          ballLapTapTimesMs = updatedTaps,
          pocketCount = pocketCount,
          ballOppositeRotor = state.ballOppositeRotor,
          nowMs = now,
        )
      state.copy(
        ballLapTapsMs = updatedTaps,
        estimate = est,
        isTrackingActive = true,
        lastUpdatedMs = now,
      )
    }
    ensureLiveTicker()
  }

  fun toggleBallOppositeRotor() {
    val pocketCount = uiState.value.prediction.wheelType.pocketCount
    val now = System.currentTimeMillis()
    liveReaderState.update { state ->
      val nextOpp = !state.ballOppositeRotor
      val est =
        LiveKinematicsCalculator.estimate(
          wheelZeroTapTimesMs = state.wheelZeroTapsMs,
          ballLapTapTimesMs = state.ballLapTapsMs,
          pocketCount = pocketCount,
          ballOppositeRotor = nextOpp,
          nowMs = now,
        )
      state.copy(ballOppositeRotor = nextOpp, estimate = est, lastUpdatedMs = now)
    }
  }

  fun resetLiveReader() {
    liveTickerJob?.cancel()
    liveTickerJob = null
    liveReaderState.value = LiveReaderState(ballOppositeRotor = liveReaderState.value.ballOppositeRotor)
  }

  private fun ensureLiveTicker() {
    if (liveTickerJob?.isActive == true) return
    liveTickerJob =
      viewModelScope.launch {
        while (true) {
          delay(200)
          val state = liveReaderState.value
          if (!state.isTrackingActive) break
          val now = System.currentTimeMillis()
          // Auto-pause ticker if idle > 18s
          if (now - state.lastUpdatedMs > 18_000L && state.ballLapTapsMs.isNotEmpty()) {
            liveTickerJob = null
            break
          }
          val pocketCount = uiState.value.prediction.wheelType.pocketCount
          val updatedEst =
            LiveKinematicsCalculator.estimate(
              wheelZeroTapTimesMs = state.wheelZeroTapsMs,
              ballLapTapTimesMs = state.ballLapTapsMs,
              pocketCount = pocketCount,
              ballOppositeRotor = state.ballOppositeRotor,
              nowMs = now,
            )
          if (updatedEst != null) {
            liveReaderState.update { it.copy(estimate = updatedEst) }
          }
        }
      }
  }

  private data class TelemetryBundle(
    val sessions: List<WheelSessionSummary>,
    val activeSession: WheelSessionSummary?,
    val spins: List<SpinObservation>,
    val direction: SpinDirection,
    val liveReader: LiveReaderState,
  )

  private data class WatcherBundle(
    val state: WatcherRuntimeState,
    val config: WatcherConfig,
    val aiState: AiForecastState,
    val physics: PhysicsTelemetrySnapshot,
  )

  private data class UiControlsBundle(
    val tab: AppTab,
    val isNumberPadOpen: Boolean,
    val inspectedPocketId: Int?,
    val isInitialized: Boolean,
    val watcherState: WatcherRuntimeState,
    val watcherConfig: WatcherConfig,
    val aiForecastState: AiForecastState,
    val physics: PhysicsTelemetrySnapshot,
  )

  class Factory(private val repository: WheelRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
      WheelViewModel(repository) as T
  }
}
