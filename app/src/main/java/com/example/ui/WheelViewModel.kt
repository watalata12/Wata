package com.example.ui

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AiForecastState
import com.example.ai.AstraTacticianState
import com.example.ai.GeminiPredictorRepository
import com.example.ai.GeminiSpinForecast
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
import com.example.watcher.TableTiltEstimator
import com.example.watcher.WatcherConfig
import com.example.watcher.WatcherDetectionMode
import com.example.watcher.WatcherRuntimeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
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
  val cloudErrorMessage: String? = null,
  val watcherState: WatcherRuntimeState = WatcherRuntimeState(),
  val watcherConfig: WatcherConfig = WatcherConfig(),
  val aiForecastState: AiForecastState = AiForecastState.Idle,
  val astraTacticianState: AstraTacticianState = AstraTacticianState.Idle,
  val physics: PhysicsTelemetrySnapshot = PhysicsTelemetrySnapshot(),
)

class AstraAiClient(context: Context) {
  private val appContext = context.applicationContext

  suspend fun predictNextSpin(
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
  ): GeminiSpinForecast =
    GeminiPredictorRepository.predictNextSpin(
      context = appContext,
      snapshot = snapshot,
      recentSpins = recentSpins,
      physics = physics,
    )

  fun askAstraTacticianStream(
    question: String,
    snapshot: PredictionSnapshot,
    recentSpins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
    currentForecast: GeminiSpinForecast?,
  ): Flow<String> =
    GeminiPredictorRepository.askAstraTacticianStream(
      context = appContext,
      question = question,
      snapshot = snapshot,
      recentSpins = recentSpins,
      physics = physics,
      currentForecast = currentForecast,
    )
}

class WheelViewModel(
  private val repository: WheelRepository,
  private val aiClient: AstraAiClient,
) : ViewModel() {

  private val selectedTab = MutableStateFlow(AppTab.DASHBOARD)
  private val activeDirection = MutableStateFlow(SpinDirection.CW)
  private val liveReaderState = MutableStateFlow(LiveReaderState())
  private val isNumberPadOpen = MutableStateFlow(false)
  private val inspectedPocketId = MutableStateFlow<Int?>(null)
  private val isInitialized = MutableStateFlow(false)
  private val cloudErrorMessage = MutableStateFlow<String?>(null)
  private val astraTacticianState = MutableStateFlow<AstraTacticianState>(AstraTacticianState.Idle)

  private var liveTickerJob: Job? = null

  init {
    viewModelScope.launch {
      repository.ensureActiveSession().onFailure { err ->
        cloudErrorMessage.value = err.localizedMessage ?: "Failed to initialize wheel session."
      }
      isInitialized.value = true
    }
  }

  private val telemetryBundle =
    combine(
      repository.observeSessions().catch { emit(emptyList()) },
      repository.observeActiveSession().catch { emit(null) },
      repository.observeActiveSpins().catch { emit(emptyList()) },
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
      astraTacticianState,
      cloudErrorMessage,
    ) { values ->
      UiControlsBundle(
        tab = values[0] as AppTab,
        isNumberPadOpen = values[1] as Boolean,
        inspectedPocketId = values[2] as Int?,
        isInitialized = values[3] as Boolean,
        astraTacticianState = values[4] as AstraTacticianState,
        cloudError = values[5] as String?,
      )
    }

  private val analyzedPredictionFlow =
    telemetryBundle.map { bundle ->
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
      bundle to snapshot
    }

  val uiState: StateFlow<WheelUiState> =
    combine(analyzedPredictionFlow, uiControlsBundle, watcherBundle) { (bundle, snapshot), controls, wb ->
      val curPhy = wb.physics
      val effectivePhysics =
        if (!curPhy.isSpinInMotion) {
          val tilt = TableTiltEstimator.inferFromWheelDistribution(snapshot)
          curPhy.copy(
            tableTiltDeg = tilt.tiltDeg,
            tableTiltAzimuthDeg = tilt.azimuthDeg,
            tableTiltSummary = tilt.summary,
          )
        } else {
          curPhy
        }
      val effectiveAiState =
        when (wb.aiState) {
          is AiForecastState.Loading, is AiForecastState.Error -> wb.aiState
          else -> {
            val locked =
              GeminiPredictorRepository.computePreSpinMathForecast(
                snapshot = snapshot,
                recentSpins = bundle.spins,
                physics = effectivePhysics,
                lockForNextSpin = true,
              )
            AiForecastState.Ready(locked)
          }
        }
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
        cloudErrorMessage = controls.cloudError,
        watcherState = wb.state,
        watcherConfig = wb.config,
        aiForecastState = effectiveAiState,
        astraTacticianState = controls.astraTacticianState,
        physics = effectivePhysics,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5000L),
      initialValue = WheelUiState(),
    )

  fun dismissCloudError() {
    cloudErrorMessage.value = null
  }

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
    val dir = activeDirection.value
    val live = liveReaderState.value.estimate
    viewModelScope.launch {
      val sessionId = uiState.value.activeSession?.id
        ?: repository.ensureActiveSession().getOrNull()
        ?: return@launch
      repository.logSpin(
        sessionId = sessionId,
        pocketId = pocketId,
        direction = dir,
        wheelRpm = live?.wheelRpm,
        ballLapMs = live?.let { 60_000.0 / it.ballRpm },
      ).onFailure { err ->
        cloudErrorMessage.value = err.localizedMessage ?: "Failed to save spin."
      }
    }
  }

  fun logBatchSpins(rawSequence: String): Int {
    val wheelType = uiState.value.activeSession?.wheelType ?: WheelType.EUROPEAN
    val parsed =
      com.example.watcher.NumberOcrParser.parseBatchInput(
        raw = rawSequence,
        allowDoubleZero = wheelType == WheelType.AMERICAN,
      )
    if (parsed.isEmpty()) return 0
    val dir = activeDirection.value
    viewModelScope.launch {
      val sessionId = uiState.value.activeSession?.id
        ?: repository.ensureActiveSession().getOrNull()
        ?: return@launch
      // User enters oldest->newest or newest->oldest; we append sequentially in the order typed
      for (id in parsed) {
        repository.logSpin(
          sessionId = sessionId,
          pocketId = id,
          direction = dir,
        )
      }
    }
    return parsed.size
  }

  fun undoLastSpin() {
    viewModelScope.launch {
      val sessionId = uiState.value.activeSession?.id
        ?: repository.ensureActiveSession().getOrNull()
        ?: return@launch
      repository.undoLastSpin(sessionId).onFailure { err ->
        cloudErrorMessage.value = err.localizedMessage ?: "Failed to undo spin."
      }
    }
  }

  fun clearActiveSessionSpins() {
    val sessionId = uiState.value.activeSession?.id ?: return
    viewModelScope.launch {
      repository.clearSpins(sessionId).onFailure { err ->
        cloudErrorMessage.value = err.localizedMessage ?: "Failed to clear spins."
      }
    }
  }

  fun setWheelType(wheelType: WheelType) {
    val sessionId = uiState.value.activeSession?.id ?: return
    viewModelScope.launch {
      repository.updateActiveWheelType(sessionId, wheelType).onFailure { err ->
        cloudErrorMessage.value = err.localizedMessage ?: "Failed to update wheel type."
      }
    }
  }

  fun createSession(name: String, wheelType: WheelType) {
    viewModelScope.launch {
      repository.createSession(name, wheelType)
        .onSuccess { selectedTab.value = AppTab.DASHBOARD }
        .onFailure { err ->
          cloudErrorMessage.value = err.localizedMessage ?: "Failed to create cloud session."
        }
    }
  }

  fun selectSession(sessionId: String) {
    viewModelScope.launch {
      repository.selectSession(sessionId)
        .onSuccess { selectedTab.value = AppTab.DASHBOARD }
        .onFailure { err ->
          cloudErrorMessage.value = err.localizedMessage ?: "Failed to switch session."
        }
    }
  }

  fun deleteSession(sessionId: String) {
    viewModelScope.launch {
      repository.deleteSession(sessionId).onFailure { err ->
        cloudErrorMessage.value = err.localizedMessage ?: "Failed to delete session."
      }
    }
  }

  fun runCalibrationTest(wheelType: WheelType, mode: CalibrationMode) {
    viewModelScope.launch {
      repository.createCalibrationTestSession(wheelType, mode, spinCount = 90)
        .onSuccess { selectedTab.value = AppTab.DASHBOARD }
        .onFailure { err ->
          cloudErrorMessage.value = err.localizedMessage ?: "Failed to create calibration session."
        }
    }
  }

  // --- Astra AI Next-Spin Forecast & Tactician Q&A ---

  private var aiJob: Job? = null
  private var tacticianJob: Job? = null

  fun requestAiForecast() {
    if (aiJob?.isActive == true) return
    val current = uiState.value
    aiJob =
      viewModelScope.launch {
        ScreenWatcherBus.publishAiState(AiForecastState.Loading)
        try {
          val forecast =
            aiClient.predictNextSpin(
              snapshot = current.prediction,
              recentSpins = current.spins,
              physics = current.physics,
            )
          ScreenWatcherBus.publishAiState(AiForecastState.Ready(forecast))
        } catch (e: TimeoutCancellationException) {
          Log.e(TAG, "Astra AI forecast timed out", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error("Astra AI timed out. Please try again.")
          )
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.e(TAG, "Astra AI forecast failed", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error(e.localizedMessage ?: "Astra AI failed.")
          )
        }
      }
  }

  fun askAstraQuestion(question: String) {
    val trimmed = question.trim()
    if (trimmed.isEmpty()) return
    tacticianJob?.cancel()
    val current = uiState.value
    val currentForecast = (current.aiForecastState as? AiForecastState.Ready)?.forecast
    tacticianJob =
      viewModelScope.launch {
        astraTacticianState.value = AstraTacticianState.Loading
        try {
          var finalAnswer = ""
          aiClient.askAstraTacticianStream(
            question = trimmed,
            snapshot = current.prediction,
            recentSpins = current.spins,
            physics = current.physics,
            currentForecast = currentForecast,
          ).collect { partial ->
            finalAnswer = partial
            astraTacticianState.value = AstraTacticianState.Streaming(trimmed, partial)
          }
          if (finalAnswer.isNotBlank()) {
            astraTacticianState.value = AstraTacticianState.Ready(trimmed, finalAnswer)
          } else {
            astraTacticianState.value = AstraTacticianState.Error("Astra AI returned an empty response.")
          }
        } catch (e: TimeoutCancellationException) {
          Log.e(TAG, "Astra tactician timed out", e)
          astraTacticianState.value = AstraTacticianState.Error("Astra AI timed out. Please try again.")
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.e(TAG, "Astra tactician failed", e)
          astraTacticianState.value =
            AstraTacticianState.Error(e.localizedMessage ?: "Astra AI request failed.")
        }
      }
  }

  fun dismissAstraTactician() {
    tacticianJob?.cancel()
    astraTacticianState.value = AstraTacticianState.Idle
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

  fun setAutoPredictBeforeDrop(enabled: Boolean) {
    ScreenWatcherBus.updateConfig { it.copy(autoPredictBeforeDrop = enabled) }
  }

  fun setAutoAiOnSpin(enabled: Boolean) {
    ScreenWatcherBus.updateConfig { it.copy(autoAiOnSpin = enabled) }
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
    val astraTacticianState: AstraTacticianState,
    val cloudError: String?,
  )

  private companion object {
    const val TAG = "WheelViewModel"
  }
}
