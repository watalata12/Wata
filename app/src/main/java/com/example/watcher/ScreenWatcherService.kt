package com.example.watcher

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.MainActivity
import com.example.R
import com.example.ai.AiForecastState
import com.example.ai.GeminiPredictorRepository
import com.example.data.WheelRepository
import com.example.engine.PredictionSnapshot
import com.example.engine.RoulettePredictorEngine
import com.example.engine.SpinDirection
import com.example.engine.SpinObservation
import com.example.engine.WheelType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ScreenWatcherService : Service() {

  companion object {
    private const val TAG = "ScreenWatcherService"

    const val ACTION_START = "com.example.watcher.ACTION_START"
    const val ACTION_STOP = "com.example.watcher.ACTION_STOP"
    const val ACTION_TOGGLE_PAUSE = "com.example.watcher.ACTION_TOGGLE_PAUSE"
    const val ACTION_UNDO_LAST = "com.example.watcher.ACTION_UNDO_LAST"
    const val ACTION_REFRESH_HUD = "com.example.watcher.ACTION_REFRESH_HUD"
    const val ACTION_AI_SCAN_SCREEN = "com.example.watcher.ACTION_AI_SCAN_SCREEN"

    const val EXTRA_RESULT_CODE = "extra_result_code"
    const val EXTRA_RESULT_DATA = "extra_result_data"

    private const val CHANNEL_ID = "wheelpulse_auto_watcher"
    private const val NOTIFICATION_ID = 4107

    fun buildStartIntent(context: Context, resultCode: Int, data: Intent): Intent =
      Intent(context, ScreenWatcherService::class.java).apply {
        action = ACTION_START
        putExtra(EXTRA_RESULT_CODE, resultCode)
        putExtra(EXTRA_RESULT_DATA, data)
      }

    fun buildStopIntent(context: Context): Intent =
      Intent(context, ScreenWatcherService::class.java).apply { action = ACTION_STOP }

    fun buildTogglePauseIntent(context: Context): Intent =
      Intent(context, ScreenWatcherService::class.java).apply { action = ACTION_TOGGLE_PAUSE }

    fun buildUndoIntent(context: Context): Intent =
      Intent(context, ScreenWatcherService::class.java).apply { action = ACTION_UNDO_LAST }

    fun buildAiScanIntent(context: Context): Intent =
      Intent(context, ScreenWatcherService::class.java).apply { action = ACTION_AI_SCAN_SCREEN }
  }

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val mainHandler = Handler(Looper.getMainLooper())

  private lateinit var repository: WheelRepository
  private val detector = SpinStreamDetector(requiredStabilityFrames = 2, absenceClearFrames = 3)
  private val motionAnalyzer = ScreenMotionAnalyzer()

  private var mediaProjection: MediaProjection? = null
  private var virtualDisplay: VirtualDisplay? = null
  private var imageReader: ImageReader? = null
  private var hudManager: FloatingHudManager? = null

  private val frameBufferLock = Any()
  private val frameRingBuffer = ArrayDeque<Bitmap>()

  private var scanJob: Job? = null
  private var predictionSyncJob: Job? = null
  private var configSyncJob: Job? = null
  private var aiSyncJob: Job? = null
  private var aiRefreshJob: Job? = null

  private var screenWidthPx: Int = 1080
  private var screenHeightPx: Int = 1920
  private var captureWidthPx: Int = 1080
  private var captureHeightPx: Int = 1920
  private var captureDensityDpi: Int = 320
  private var wasInForegroundOnLastTick = false
  private var lastSyncedStrip: List<Int> = emptyList()
  private var lastSyncedGrid: List<Int> = emptyList()
  @Volatile private var isViewingStatsGrid = false
  private var lastOpticalRotorRpm: Double? = null
  private var lastOpticalBallRpm: Double? = null
  private var lastOpticalBallLapMs: Double? = null
  private var lastOpticalDecel: Double = 3.0
  private var lastOpticalBounces: Int = 0
  private var lastOpticalMotionAtMs: Long = 0L
  private var wasSpinInMotion = false
  private var lastCapturedCleanFrame: Bitmap? = null
  private var capturedFrameCounter = 0

  private val projectionCallback =
    object : MediaProjection.Callback() {
      override fun onStop() {
        mainHandler.post { stopWatcherCleanly() }
      }
    }

  override fun onCreate() {
    super.onCreate()
    createNotificationChannel()
    repository = WheelRepository(applicationContext)
    hudManager =
      FloatingHudManager(
        context = applicationContext,
        onAiScanScreen = { triggerAiScreenScan(isPreSpinTrigger = true) },
        onTogglePause = { togglePause() },
        onUndoLast = { undoLastSpin() },
        onStopWatcher = { stopWatcherCleanly() },
      )
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        stopWatcherCleanly()
        return START_NOT_STICKY
      }
      ACTION_TOGGLE_PAUSE -> {
        togglePause()
        return START_STICKY
      }
      ACTION_UNDO_LAST -> {
        undoLastSpin()
        return START_STICKY
      }
      ACTION_REFRESH_HUD -> {
        syncHudVisibility()
        return START_STICKY
      }
      ACTION_AI_SCAN_SCREEN -> {
        triggerAiScreenScan(isPreSpinTrigger = true)
        return START_STICKY
      }
      ACTION_START -> {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val resultData =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
          } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
          }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
          stopSelf()
          return START_NOT_STICKY
        }

        val initialNotif =
          buildNotification(
            ScreenWatcherBus.state.value,
            ScreenWatcherBus.latestPrediction.value,
            ScreenWatcherBus.aiState.value,
          )
        ServiceCompat.startForeground(
          this,
          NOTIFICATION_ID,
          initialNotif,
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
          } else {
            0
          },
        )

        startProjectionSession(resultCode, resultData)
        return START_STICKY
      }
      else -> return START_NOT_STICKY
    }
  }

  private fun startProjectionSession(resultCode: Int, resultData: Intent) {
    releaseProjectionResources()
    detector.reset()
    motionAnalyzer.reset()
    clearFrameBuffer()
    lastSyncedStrip = emptyList()
    lastSyncedGrid = emptyList()
    isViewingStatsGrid = false
    capturedFrameCounter = 0
    clearLastCleanFrame()

    val projectionManager = getSystemService(MediaProjectionManager::class.java)
    val projection =
      runCatching { projectionManager.getMediaProjection(resultCode, resultData) }.getOrNull()
    if (projection == null) {
      ScreenWatcherBus.updateState {
        it.copy(isRunning = false, errorMessage = "Screen capture permission was not granted.")
      }
      stopSelf()
      return
    }

    mediaProjection = projection
    projection.registerCallback(projectionCallback, mainHandler)

    computeCaptureDimensions()
    val reader = ImageReader.newInstance(captureWidthPx, captureHeightPx, PixelFormat.RGBA_8888, 3)
    imageReader = reader

    virtualDisplay =
      projection.createVirtualDisplay(
        "WheelPulseScreenWatcher",
        captureWidthPx,
        captureHeightPx,
        captureDensityDpi,
        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
        reader.surface,
        null,
        mainHandler,
      )

    ScreenWatcherBus.updateState {
      it.copy(
        isRunning = true,
        isPaused = false,
        hasOverlayPermission = Settings.canDrawOverlays(this),
        statusMessage = "Armed — reading all past hits & locking pre-spin calls",
        errorMessage = null,
      )
    }

    syncHudVisibility()
    startPredictionSyncLoop()
    startAiSyncLoop()
    startConfigSyncLoop()
    startCaptureScanLoop()
  }

  private fun computeCaptureDimensions() {
    val wm = getSystemService(WindowManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val bounds = wm.maximumWindowMetrics.bounds
      screenWidthPx = bounds.width().coerceAtLeast(360)
      screenHeightPx = bounds.height().coerceAtLeast(640)
      captureDensityDpi = resources.displayMetrics.densityDpi
    } else {
      val metrics = DisplayMetrics()
      @Suppress("DEPRECATION")
      wm.defaultDisplay.getRealMetrics(metrics)
      screenWidthPx = metrics.widthPixels.coerceAtLeast(360)
      screenHeightPx = metrics.heightPixels.coerceAtLeast(640)
      captureDensityDpi = metrics.densityDpi
    }

    // Preserve crisp native width (up to 1080px on short side, 2400px on long side)
    // so small white-on-colored roulette chips stay sharp for ML Kit OCR.
    val shortSide = minOf(screenWidthPx, screenHeightPx).toFloat()
    val longSide = maxOf(screenWidthPx, screenHeightPx).toFloat()
    val scale = minOf(1f, 1080f / shortSide, 2400f / longSide)
    captureWidthPx = (screenWidthPx * scale).toInt().coerceAtLeast(480)
    captureHeightPx = (screenHeightPx * scale).toInt().coerceAtLeast(720)
  }

  private fun startPredictionSyncLoop() {
    predictionSyncJob?.cancel()
    predictionSyncJob =
      serviceScope.launch {
        repository.observeActiveSession().collectLatest { session ->
          if (session == null) return@collectLatest
          repository.observeSpinsForSession(session.id).collectLatest { spins ->
            val snapshot =
              RoulettePredictorEngine.analyze(
                wheelType = session.wheelType,
                spins = spins,
                activeDirection = spins.lastOrNull()?.direction ?: SpinDirection.CW,
                includeWalkForward = false,
              )
            ScreenWatcherBus.publishPrediction(snapshot)
            val tilt = TableTiltEstimator.inferFromWheelDistribution(snapshot)
            val currentPhy = ScreenWatcherBus.physics.value
            val effectiveInMotion = currentPhy.isSpinInMotion && !isViewingStatsGrid
            if (!effectiveInMotion) {
              ScreenWatcherBus.publishPhysics(
                currentPhy.copy(
                  isSpinInMotion = false,
                  tableTiltDeg = tilt.tiltDeg,
                  tableTiltAzimuthDeg = tilt.azimuthDeg,
                  tableTiltSummary = tilt.summary,
                )
              )
              // Lock the next PRE-SPIN forecast immediately whenever spin history updates BEFORE the next spin!
              val locked =
                GeminiPredictorRepository.computePreSpinMathForecast(
                  snapshot = snapshot,
                  recentSpins = spins,
                  physics = ScreenWatcherBus.physics.value,
                  lockForNextSpin = true,
                )
              ScreenWatcherBus.publishAiState(AiForecastState.Ready(locked))
            }
            withContext(Dispatchers.Main) {
              updateUiSurfaces(
                ScreenWatcherBus.state.value,
                snapshot,
                ScreenWatcherBus.aiState.value,
                ScreenWatcherBus.physics.value,
              )
            }
          }
        }
      }
  }

  private fun startAiSyncLoop() {
    aiSyncJob?.cancel()
    aiSyncJob =
      serviceScope.launch {
        ScreenWatcherBus.aiState.collectLatest { aiState ->
          withContext(Dispatchers.Main) {
            updateUiSurfaces(
              ScreenWatcherBus.state.value,
              ScreenWatcherBus.latestPrediction.value,
              aiState,
              ScreenWatcherBus.physics.value,
            )
          }
        }
      }
  }

  private fun startConfigSyncLoop() {
    configSyncJob?.cancel()
    configSyncJob =
      serviceScope.launch {
        ScreenWatcherBus.config.collectLatest {
          withContext(Dispatchers.Main) { syncHudVisibility() }
        }
      }
  }

  private fun startCaptureScanLoop() {
    scanJob?.cancel()
    scanJob =
      serviceScope.launch {
        repository.ensureActiveSession()
        while (isActive) {
          val cfg = ScreenWatcherBus.config.value
          val state = ScreenWatcherBus.state.value

          if (!state.isRunning || state.isPaused) {
            delay(380L)
            continue
          }

          if (state.isAppInForeground) {
            if (!wasInForegroundOnLastTick) {
              wasInForegroundOnLastTick = true
              motionAnalyzer.reset()
              detector.reset()
              clearFrameBuffer()
              clearLastCleanFrame()
              lastSyncedStrip = emptyList()
              lastSyncedGrid = emptyList()
              isViewingStatsGrid = false
              wasSpinInMotion = false
              lastOpticalRotorRpm = null
              lastOpticalBallRpm = null
              lastOpticalBallLapMs = null
              lastOpticalBounces = 0
              runCatching { imageReader?.acquireLatestImage()?.close() }
              val tilt = TableTiltEstimator.inferFromWheelDistribution(ScreenWatcherBus.latestPrediction.value)
              ScreenWatcherBus.publishPhysics(
                PhysicsTelemetrySnapshot(
                  tableTiltDeg = tilt.tiltDeg,
                  tableTiltAzimuthDeg = tilt.azimuthDeg,
                  tableTiltSummary = tilt.summary,
                )
              )
            }
            delay(400L)
            continue
          }

          if (wasInForegroundOnLastTick) {
            wasInForegroundOnLastTick = false
            motionAnalyzer.reset()
            detector.reset()
            clearFrameBuffer()
            clearLastCleanFrame()
            lastSyncedStrip = emptyList()
            lastSyncedGrid = emptyList()
            isViewingStatsGrid = false
            delay(450L)
          }

          val freshFrame = captureFullScreenMaskedBitmap()
          val frameToAnalyze =
            if (freshFrame != null) {
              capturedFrameCounter++
              updateLastCleanFrame(freshFrame)
              pushFrameToRingBuffer(freshFrame)
              freshFrame
            } else {
              // Static screen fallback: MediaProjection emits no new image when pixels don't move
              getLastCleanFrameCopy()
            }

          if (frameToAnalyze != null) {
            try {
              val latestSnapshot = ScreenWatcherBus.latestPrediction.value
              val physics =
                if (freshFrame != null) motionAnalyzer.analyzeFrame(frameToAnalyze, latestSnapshot)
                else ScreenWatcherBus.physics.value
              if (freshFrame != null && !isViewingStatsGrid) {
                ScreenWatcherBus.publishPhysics(physics)
                if (physics.isSpinInMotion && physics.estimatedRotorRpm > 1.0) {
                  lastOpticalRotorRpm = physics.estimatedRotorRpm
                  lastOpticalBallRpm = physics.estimatedBallRpm.takeIf { it > 2.0 }
                  lastOpticalBallLapMs = physics.ballLapMs.takeIf { it > 100.0 }
                  lastOpticalDecel = physics.ballDecelRpmPerSec.coerceIn(1.2, 18.0)
                  lastOpticalBounces = physics.spinBounceCount
                  lastOpticalMotionAtMs = System.currentTimeMillis()
                }
                val spinJustSettled = wasSpinInMotion && !physics.isSpinInMotion
                wasSpinInMotion = physics.isSpinInMotion
                if (spinJustSettled) {
                  repository.observeActiveSession().first()?.let { session ->
                    lockPreSpinPredictionAfterUpdate(session.id, session.wheelType, physics)
                  }
                }
              }

              // Run OCR on every tick so we catch landed numbers, history strips & LAST 500 grids immediately
              runOcrDetectionOnFrame(frameToAnalyze, cfg, physics)

              withContext(Dispatchers.Main) {
                updateUiSurfaces(
                  ScreenWatcherBus.state.value,
                  ScreenWatcherBus.latestPrediction.value,
                  ScreenWatcherBus.aiState.value,
                  ScreenWatcherBus.physics.value,
                )
              }
            } catch (e: CancellationException) {
              throw e
            } catch (e: Throwable) {
              Log.w(TAG, "Skipped transient capture frame", e)
            } finally {
              if (frameToAnalyze !== freshFrame && !frameToAnalyze.isRecycled) {
                frameToAnalyze.recycle()
              }
            }
          }

          delay(cfg.scanIntervalMs.coerceIn(320L, 900L))
        }
      }
  }

  private suspend fun runOcrDetectionOnFrame(
    fullFrame: Bitmap,
    cfg: WatcherConfig,
    physics: PhysicsTelemetrySnapshot,
  ) {
    val preset = cfg.regionPreset
    val left = (fullFrame.width * preset.leftFraction).toInt().coerceIn(0, fullFrame.width - 10)
    val top = (fullFrame.height * preset.topFraction).toInt().coerceIn(0, fullFrame.height - 10)
    val right = (fullFrame.width * preset.rightFraction).toInt().coerceIn(left + 10, fullFrame.width)
    val bottom = (fullFrame.height * preset.bottomFraction).toInt().coerceIn(top + 10, fullFrame.height)

    val cropped =
      Bitmap.createBitmap(
        fullFrame,
        left,
        top,
        (right - left).coerceAtLeast(16),
        (bottom - top).coerceAtLeast(16),
      )

    try {
      val activeSession = repository.observeActiveSession().first() ?: return
      val wheelType = activeSession.wheelType
      val scaleX = screenWidthPx.toFloat() / fullFrame.width.toFloat()
      val scaleY = screenHeightPx.toFloat() / fullFrame.height.toFloat()
      val excl = ScreenWatcherBus.hudExclusionRect

      // Run 3-pass OCR (native + 1.5x upscaled contrast + inverted fallback)
      val ocrResult =
        GeminiPredictorRepository.recognizeTokensWithDebug(
          bitmap = cropped,
          wheelType = wheelType,
          excludeLeft = excl?.let { it.left - left * scaleX },
          excludeTop = excl?.let { it.top - top * scaleY },
          excludeRight = excl?.let { it.right - left * scaleX },
          excludeBottom = excl?.let { it.bottom - top * scaleY },
          minTopY = (screenHeightPx * 0.022f) - top * scaleY,
          scaleX = scaleX,
          scaleY = scaleY,
        )
      val rawTokens = ocrResult.tokens

      val extracted =
        NumberOcrParser.extractHistorySequence(rawTokens, ocrResult.rawTextSnippet)
      val statsGridVisible = ocrResult.isStatsGrid || extracted.isStatsGrid
      val labelsPreview = extracted.tokens.take(12).map { it.displayLabel }
      ScreenWatcherBus.updateState {
        it.copy(
          recentRecognizedLabels = labelsPreview,
          framesCaptured = capturedFrameCounter,
          lastOcrTokenCount = rawTokens.size,
          lastOcrRawSnippet = ocrResult.rawTextSnippet,
          hasOverlayPermission = Settings.canDrawOverlays(this@ScreenWatcherService),
        )
      }

      if (statsGridVisible) {
        // Never let scrolling a Statistics / LAST 500 grid trigger a false SPINNING lock
        isViewingStatsGrid = true
        motionAnalyzer.reset()
        val calmPhysics = physics.copy(isSpinInMotion = false)
        ScreenWatcherBus.publishPhysics(calmPhysics)

        val gridIds = extracted.tokens.map { it.pocketId }.take(500)
        if (gridIds.size >= 6 && gridIds != lastSyncedGrid) {
          lastSyncedGrid = gridIds
          val existingSpins = repository.observeSpinsForSession(activeSession.id).first()
          val imported =
            repository
              .importVisibleHistory(
                sessionId = activeSession.id,
                newestFirstPocketIds = gridIds,
                existingOldestFirst = existingSpins,
                isStatsGrid = true,
              )
              .getOrDefault(0)
          if (imported > 0) {
            val latestId = gridIds.first()
            val latestLabel = GeminiPredictorRepository.formatPocketLabel(latestId)
            ScreenWatcherBus.updateState { st ->
              st.copy(
                autoCaughtCount = st.autoCaughtCount + imported,
                lastCaughtSpin = AutoCaughtSpin(latestId, latestLabel, System.currentTimeMillis()),
                statusMessage = "Read +$imported hits from grid · Updated call",
              )
            }
          }
          lockPreSpinPredictionAfterUpdate(activeSession.id, wheelType, calmPhysics)
        }
        return
      }

      isViewingStatsGrid = false

      // Continuously sync any newly visible stabilized history strip OR log the single new spin — NEVER both!
      val newPocketId = detector.onFrame(rawTokens, cfg.detectionMode)
      val stabilizedStrip = detector.stabilizedHistoryStrip()
      if (newPocketId != null) {
        if (stabilizedStrip != null && stabilizedStrip.size >= 2) {
          lastSyncedStrip = stabilizedStrip
        }
        val recentOpticalValid = System.currentTimeMillis() - lastOpticalMotionAtMs <= 25_000L
        val recordedRpm =
          physics.estimatedRotorRpm.takeIf { it > 0.5 }
            ?: if (recentOpticalValid) lastOpticalRotorRpm else null
        val recordedBallLap =
          physics.ballLapMs.takeIf { it > 100.0 }
            ?: if (recentOpticalValid) lastOpticalBallLapMs else null
        repository.logSpin(
          sessionId = activeSession.id,
          pocketId = newPocketId,
          direction = SpinDirection.CW,
          wheelRpm = recordedRpm,
          ballLapMs = recordedBallLap,
        )
        val label = GeminiPredictorRepository.formatPocketLabel(newPocketId)
        val caughtSpin =
          AutoCaughtSpin(
            pocketId = newPocketId,
            displayLabel = label,
            timestampMs = System.currentTimeMillis(),
          )
        ScreenWatcherBus.updateState {
          it.copy(
            autoCaughtCount = it.autoCaughtCount + 1,
            lastCaughtSpin = caughtSpin,
            statusMessage = "Hit $label logged · Next pre-spin locked",
          )
        }
        lockPreSpinPredictionAfterUpdate(activeSession.id, wheelType, physics)
      } else if (stabilizedStrip != null && stabilizedStrip.size >= 2 && stabilizedStrip != lastSyncedStrip) {
        lastSyncedStrip = stabilizedStrip
        val existingSpins = repository.observeSpinsForSession(activeSession.id).first()
        val imported =
          repository
            .importVisibleHistory(
              sessionId = activeSession.id,
              newestFirstPocketIds = stabilizedStrip,
              existingOldestFirst = existingSpins,
              isStatsGrid = false,
            )
            .getOrDefault(0)
        if (imported > 0) {
          val latestId = stabilizedStrip.first()
          val latestLabel = GeminiPredictorRepository.formatPocketLabel(latestId)
          ScreenWatcherBus.updateState { st ->
            st.copy(
              autoCaughtCount = st.autoCaughtCount + imported,
              lastCaughtSpin = AutoCaughtSpin(latestId, latestLabel, System.currentTimeMillis()),
              statusMessage = "Imported +$imported past hits · Pre-spin locked",
            )
          }
          lockPreSpinPredictionAfterUpdate(activeSession.id, wheelType, physics)
        }
      }
    } finally {
      cropped.recycle()
    }
  }

  private suspend fun lockPreSpinPredictionAfterUpdate(
    sessionId: String,
    wheelType: WheelType,
    physics: PhysicsTelemetrySnapshot,
  ) {
    val updatedSpins = repository.observeSpinsForSession(sessionId).first()
    val activeDir = updatedSpins.lastOrNull()?.direction ?: SpinDirection.CW
    val baseSnapshot =
      RoulettePredictorEngine.analyze(
        wheelType = wheelType,
        spins = updatedSpins,
        activeDirection = activeDir,
        includeWalkForward = false,
      )
    val opticalKinematics =
      if (!isViewingStatsGrid) buildOpticalKinematicsEstimate(baseSnapshot) else null
    val snapshot =
      if (opticalKinematics != null) {
        RoulettePredictorEngine.analyze(
          wheelType = wheelType,
          spins = updatedSpins,
          activeDirection = activeDir,
          liveKinematics = opticalKinematics,
          includeWalkForward = false,
        )
      } else {
        baseSnapshot
      }
    ScreenWatcherBus.publishPrediction(snapshot)
    val locked =
      GeminiPredictorRepository.computePreSpinMathForecast(
        snapshot = snapshot,
        recentSpins = updatedSpins,
        physics = physics,
        lockForNextSpin = true,
      )
    ScreenWatcherBus.publishAiState(AiForecastState.Ready(locked))
  }

  /**
   * Builds a conservative LiveKinematicsEstimate from the most recent optically-observed spin:
   * combines measured rotor RPM, ball RPM/decel, bounce count scatter, and wheel-plane tilt azimuth.
   */
  private fun buildOpticalKinematicsEstimate(
    baseSnapshot: PredictionSnapshot,
  ): com.example.engine.LiveKinematicsEstimate? {
    val isRecent = System.currentTimeMillis() - lastOpticalMotionAtMs <= 30_000L
    val rotorRpm = lastOpticalRotorRpm?.takeIf { isRecent && it > 2.0 } ?: return null
    val ballRpm = lastOpticalBallRpm?.takeIf { it > 4.0 } ?: return null
    if (baseSnapshot.totalSpins < 12) return null

    val n = baseSnapshot.wheelType.pocketCount
    val tilt = TableTiltEstimator.inferFromWheelDistribution(baseSnapshot)
    val tiltBiasIdx = ((tilt.azimuthDeg / 360.0) * n) % n
    val baseIdx = baseSnapshot.recommendedCenter.wheelIndex.toDouble()
    val effectiveDecel = maxOf(1.8, lastOpticalDecel)
    val estDropSec = ((ballRpm - 14.0).coerceAtLeast(0.0) / effectiveDecel).coerceIn(0.4, 12.0)
    val relStep = (((ballRpm + rotorRpm) / 60.0) * estDropSec * n) % n

    // Blend base statistical center, observed speed shift, and wheel-plane tilt azimuth
    val blendedAngle =
      if (tilt.tiltDeg >= 0.45) {
        val tiltRad = (2.0 * Math.PI * tiltBiasIdx) / n
        val speedRad = (2.0 * Math.PI * ((baseIdx + relStep) % n)) / n
        val cx = 0.55 * kotlin.math.cos(speedRad) + 0.45 * kotlin.math.cos(tiltRad)
        val sy = 0.55 * kotlin.math.sin(speedRad) + 0.45 * kotlin.math.sin(tiltRad)
        (kotlin.math.atan2(sy, cx) + 2.0 * Math.PI) % (2.0 * Math.PI)
      } else {
        (2.0 * Math.PI * ((baseIdx + relStep) % n)) / n
      }
    val predictedIdx = ((blendedAngle / (2.0 * Math.PI)) * n) % n
    // More observed deflector/fret bounces genuinely widen expected pocket scatter
    val bounceScatter = (2.2 + lastOpticalBounces.coerceAtMost(8) * 0.45).coerceIn(2.2, 6.0)
    val hasStatTilt = baseSnapshot.wheelCircularStats.rayleighPValue < 0.20 || baseSnapshot.pValueSector < 0.20
    val confidence = if (hasStatTilt) 0.34 else 0.18

    return com.example.engine.LiveKinematicsEstimate(
      wheelRpm = rotorRpm,
      ballRpm = ballRpm,
      ballDecelRpmPerSec = effectiveDecel,
      estimatedDropSec = estDropSec,
      predictedWheelIndex = predictedIdx,
      scatterSigmaPockets = bounceScatter,
      confidence = confidence,
    )
  }

  private fun pushFrameToRingBuffer(frame: Bitmap) {
    synchronized(frameBufferLock) {
      frameRingBuffer.addLast(frame)
      while (frameRingBuffer.size > 3) {
        val evicted = frameRingBuffer.removeFirst()
        if (!evicted.isRecycled) evicted.recycle()
      }
    }
  }

  private fun snapshotBufferedFrames(): List<Bitmap> =
    synchronized(frameBufferLock) {
      frameRingBuffer.mapNotNull { bmp ->
        if (!bmp.isRecycled) bmp.copy(Bitmap.Config.ARGB_8888, false) else null
      }
    }

  private fun clearFrameBuffer() {
    synchronized(frameBufferLock) {
      while (frameRingBuffer.isNotEmpty()) {
        val bmp = frameRingBuffer.removeFirst()
        if (!bmp.isRecycled) bmp.recycle()
      }
    }
  }

  private fun updateLastCleanFrame(frame: Bitmap) {
    synchronized(frameBufferLock) {
      if (frame.isRecycled) return
      val old = lastCapturedCleanFrame
      lastCapturedCleanFrame = frame.copy(Bitmap.Config.ARGB_8888, false)
      if (old != null && !old.isRecycled) old.recycle()
    }
  }

  private fun getLastCleanFrameCopy(): Bitmap? =
    synchronized(frameBufferLock) {
      val cached = lastCapturedCleanFrame
      if (cached != null && !cached.isRecycled) cached.copy(Bitmap.Config.ARGB_8888, false) else null
    }

  private fun clearLastCleanFrame() {
    synchronized(frameBufferLock) {
      val old = lastCapturedCleanFrame
      lastCapturedCleanFrame = null
      if (old != null && !old.isRecycled) old.recycle()
    }
  }

  private fun triggerAiScreenScan(isPreSpinTrigger: Boolean) {
    if (aiRefreshJob?.isActive == true) return
    aiRefreshJob =
      serviceScope.launch {
        if (ScreenWatcherBus.state.value.isAppInForeground) {
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error("Switch to your roulette table first, then tap Read Hits on the floating HUD.")
          )
          return@launch
        }

        val frames = snapshotBufferedFrames().toMutableList()
        if (frames.isEmpty()) {
          captureFullScreenMaskedBitmap()?.let {
            capturedFrameCounter++
            updateLastCleanFrame(it)
            frames.add(it)
          } ?: getLastCleanFrameCopy()?.let { frames.add(it) }
        }
        if (frames.isEmpty()) {
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error("No screen frame yet — choose Entire Screen when starting Watch.")
          )
          return@launch
        }

        ScreenWatcherBus.publishAiState(AiForecastState.Loading)
        try {
          val activeSession = repository.observeActiveSession().first()
          val wheelType = activeSession?.wheelType ?: WheelType.EUROPEAN
          val existingSpins = repository.observeActiveSpins().first()
          val physics = ScreenWatcherBus.physics.value

          val scanResult =
            GeminiPredictorRepository.analyzeScreenAndPredict(
              context = applicationContext,
              frames = frames,
              wheelType = wheelType,
              existingSpins = existingSpins,
              physics = physics,
              isPreSpinTrigger = isPreSpinTrigger,
            )

          // ALWAYS import all visible past hits (including multi-row LAST 500 grids) regardless of motion!
          if (scanResult.isStatsGrid) {
            isViewingStatsGrid = true
            motionAnalyzer.reset()
          }
          val effectivePhysics =
            if (scanResult.isStatsGrid) physics.copy(isSpinInMotion = false) else physics
          if (scanResult.isStatsGrid) {
            ScreenWatcherBus.publishPhysics(effectivePhysics)
          }

          var addedCount = 0
          if (activeSession != null) {
            if (scanResult.visibleHistoryPocketIds.isNotEmpty()) {
              addedCount =
                repository
                  .importVisibleHistory(
                    sessionId = activeSession.id,
                    newestFirstPocketIds = scanResult.visibleHistoryPocketIds,
                    existingOldestFirst = existingSpins,
                    isStatsGrid = scanResult.isStatsGrid,
                  )
                  .getOrDefault(0)
            } else if (scanResult.latestResultPocketId != null) {
              val lastLogged = existingSpins.lastOrNull()?.pocketId
              if (lastLogged != scanResult.latestResultPocketId) {
                repository.logSpin(
                  sessionId = activeSession.id,
                  pocketId = scanResult.latestResultPocketId,
                  direction = SpinDirection.CW,
                )
                addedCount = 1
              }
            }
          }

          val latestId =
            scanResult.latestResultPocketId ?: scanResult.visibleHistoryPocketIds.firstOrNull()
          val updatedSpins =
            if (activeSession != null) repository.observeSpinsForSession(activeSession.id).first()
            else existingSpins
          val freshSnapshot =
            RoulettePredictorEngine.analyze(
              wheelType = wheelType,
              spins = updatedSpins,
              activeDirection = updatedSpins.lastOrNull()?.direction ?: SpinDirection.CW,
              includeWalkForward = false,
            )
          val lockedForecast =
            GeminiPredictorRepository.computePreSpinMathForecast(
              snapshot = freshSnapshot,
              recentSpins = updatedSpins,
              physics = effectivePhysics,
              lockForNextSpin = true,
            )
          ScreenWatcherBus.publishPrediction(freshSnapshot)
          ScreenWatcherBus.updateState { st ->
            st.copy(
              autoCaughtCount = st.autoCaughtCount + addedCount,
              lastCaughtSpin =
                latestId?.let { id ->
                  AutoCaughtSpin(
                    pocketId = id,
                    displayLabel = GeminiPredictorRepository.formatPocketLabel(id),
                    timestampMs = System.currentTimeMillis(),
                  )
                } ?: st.lastCaughtSpin,
              statusMessage =
                if (addedCount > 0) "Read +$addedCount hits · Pre-spin locked #${lockedForecast.primaryLabel}"
                else "Pre-spin locked #${lockedForecast.primaryLabel} (${updatedSpins.size} hits)",
            )
          }
          ScreenWatcherBus.publishAiState(AiForecastState.Ready(lockedForecast))
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.e(TAG, "OCR hit scan failed", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error(e.localizedMessage ?: "Screen scan failed.")
          )
        } finally {
          frames.forEach { bmp -> if (!bmp.isRecycled) bmp.recycle() }
        }
      }
  }

  private fun captureFullScreenMaskedBitmap(): Bitmap? {
    val reader = imageReader ?: return null
    val image = reader.acquireLatestImage() ?: return null
    var rawBitmap: Bitmap? = null
    return try {
      val planes = image.planes
      if (planes.isEmpty()) return null
      val buffer = planes[0].buffer
      val pixelStride = planes[0].pixelStride
      val rowStride = planes[0].rowStride
      val rowPadding = rowStride - pixelStride * image.width
      val bitmapWidth = image.width + rowPadding / pixelStride

      rawBitmap = Bitmap.createBitmap(bitmapWidth, image.height, Bitmap.Config.ARGB_8888)
      rawBitmap.copyPixelsFromBuffer(buffer)

      val clean = Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height)
      val excl = ScreenWatcherBus.hudExclusionRect
      if (excl != null) {
        val scaleX = image.width.toFloat() / screenWidthPx.toFloat()
        val scaleY = image.height.toFloat() / screenHeightPx.toFloat()
        val canvas = Canvas(clean)
        val maskPaint = Paint().apply { color = Color.BLACK }
        canvas.drawRect(
          excl.left * scaleX,
          excl.top * scaleY,
          excl.right * scaleX,
          excl.bottom * scaleY,
          maskPaint,
        )
      }
      clean
    } catch (_: Throwable) {
      null
    } finally {
      rawBitmap?.recycle()
      image.close()
    }
  }

  private fun togglePause() {
    ScreenWatcherBus.updateState {
      val nextPaused = !it.isPaused
      it.copy(
        isPaused = nextPaused,
        statusMessage = if (nextPaused) "Screen watcher paused" else "Watching hit numbers & pre-spin lock",
      )
    }
    updateUiSurfaces(
      ScreenWatcherBus.state.value,
      ScreenWatcherBus.latestPrediction.value,
      ScreenWatcherBus.aiState.value,
      ScreenWatcherBus.physics.value,
    )
  }

  private fun undoLastSpin() {
    serviceScope.launch {
      val activeSession = repository.observeActiveSession().first() ?: return@launch
      repository.undoLastSpin(activeSession.id)
      ScreenWatcherBus.updateState {
        it.copy(
          autoCaughtCount = (it.autoCaughtCount - 1).coerceAtLeast(0),
          statusMessage = "Undid last spin",
        )
      }
    }
  }

  private fun syncHudVisibility() {
    val st = ScreenWatcherBus.state.value
    val shouldShow =
      st.isRunning &&
        ScreenWatcherBus.config.value.showFloatingHud &&
        !st.isAppInForeground &&
        Settings.canDrawOverlays(this)
    if (shouldShow) {
      hudManager?.show()
      hudManager?.update(
        st,
        ScreenWatcherBus.latestPrediction.value,
        ScreenWatcherBus.aiState.value,
        ScreenWatcherBus.physics.value,
      )
    } else {
      hudManager?.hide()
    }
  }

  private fun updateUiSurfaces(
    state: WatcherRuntimeState,
    snapshot: PredictionSnapshot?,
    aiState: AiForecastState,
    physics: PhysicsTelemetrySnapshot,
  ) {
    hudManager?.update(state, snapshot, aiState, physics)
    val nm = getSystemService(NotificationManager::class.java)
    nm.notify(NOTIFICATION_ID, buildNotification(state, snapshot, aiState, physics))
  }

  private fun buildNotification(
    state: WatcherRuntimeState,
    snapshot: PredictionSnapshot?,
    aiState: AiForecastState,
    physics: PhysicsTelemetrySnapshot = ScreenWatcherBus.physics.value,
  ): Notification {
    val openIntent =
      PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
          flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val aiScanIntent =
      PendingIntent.getService(
        this,
        3,
        buildAiScanIntent(this),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val pauseIntent =
      PendingIntent.getService(
        this,
        1,
        buildTogglePauseIntent(this),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val stopIntent =
      PendingIntent.getService(
        this,
        2,
        buildStopIntent(this),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val preSpinPick =
      (aiState as? AiForecastState.Ready)?.forecast?.primaryLabel
        ?: snapshot?.topPockets?.firstOrNull()?.pocket?.displayLabel
    val hasSpins = (snapshot?.totalSpins ?: 0) > 0

    val title =
      when {
        state.isPaused -> "WheelPulse Paused"
        !hasSpins -> "WheelPulse Watching"
        physics.isSpinInMotion -> "SPINNING · #$preSpinPick"
        else -> "NEXT · #$preSpinPick"
      }

    val body =
      when {
        state.isPaused -> "Tap Resume to keep watching"
        !hasSpins -> "Reading past hits from screen"
        physics.isSpinInMotion -> "Locked for this spin"
        else -> "Ready for next spin"
      }

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_launcher_foreground)
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setContentIntent(openIntent)
      .addAction(0, "Read", aiScanIntent)
      .addAction(
        0,
        if (state.isPaused) getString(R.string.resume_auto_watch) else getString(R.string.pause_auto_watch),
        pauseIntent,
      )
      .addAction(0, getString(R.string.stop_auto_watch), stopIntent)
      .build()
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          getString(R.string.watcher_notif_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          description = getString(R.string.watcher_notif_channel_desc)
          setShowBadge(false)
        }
      val nm = getSystemService(NotificationManager::class.java)
      nm.createNotificationChannel(channel)
    }
  }

  private fun stopWatcherCleanly() {
    scanJob?.cancel()
    predictionSyncJob?.cancel()
    aiSyncJob?.cancel()
    aiRefreshJob?.cancel()
    configSyncJob?.cancel()
    hudManager?.hide()
    releaseProjectionResources()
    clearFrameBuffer()
    clearLastCleanFrame()
    ScreenWatcherBus.updateState {
      it.copy(
        isRunning = false,
        isPaused = false,
        statusMessage = "Auto watcher stopped",
      )
    }
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  private fun releaseProjectionResources() {
    runCatching { virtualDisplay?.release() }
    virtualDisplay = null
    runCatching { imageReader?.close() }
    imageReader = null
    runCatching {
      mediaProjection?.unregisterCallback(projectionCallback)
      mediaProjection?.stop()
    }
    mediaProjection = null
  }

  override fun onDestroy() {
    scanJob?.cancel()
    predictionSyncJob?.cancel()
    aiSyncJob?.cancel()
    aiRefreshJob?.cancel()
    configSyncJob?.cancel()
    hudManager?.hide()
    releaseProjectionResources()
    clearFrameBuffer()
    clearLastCleanFrame()
    serviceScope.cancel()
    super.onDestroy()
  }
}
