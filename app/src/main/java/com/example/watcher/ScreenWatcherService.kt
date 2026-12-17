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
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
    private const val AUTO_PRESPIN_COOLDOWN_MS = 7_500L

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
  private val detector = SpinStreamDetector()
  private val motionAnalyzer = ScreenMotionAnalyzer()

  private val textRecognizer by lazy {
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
  }

  private var mediaProjection: MediaProjection? = null
  private var virtualDisplay: VirtualDisplay? = null
  private var imageReader: ImageReader? = null
  private var hudManager: FloatingHudManager? = null

  // Rolling 3-frame ring buffer for multi-frame pre-spin ball speed, bounce & table-tilt vision
  private val frameBufferLock = Any()
  private val frameRingBuffer = ArrayDeque<Bitmap>()

  private var scanJob: Job? = null
  private var predictionSyncJob: Job? = null
  private var configSyncJob: Job? = null
  private var aiSyncJob: Job? = null
  private var aiRefreshJob: Job? = null

  private var screenWidthPx: Int = 1080
  private var screenHeightPx: Int = 1920
  private var captureWidthPx: Int = 720
  private var captureHeightPx: Int = 1280
  private var captureDensityDpi: Int = 320
  private var wasInForegroundOnLastTick = false

  @Volatile
  private var hasPrePredictedCurrentSpin = false

  @Volatile
  private var lastAutoPreSpinTriggerMs = 0L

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
    hasPrePredictedCurrentSpin = false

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
    val reader = ImageReader.newInstance(captureWidthPx, captureHeightPx, PixelFormat.RGBA_8888, 2)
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
        statusMessage = "Armed — switch to your roulette table for pre-spin calls",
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

    val maxDim = 720f
    val scale = minOf(1f, maxDim / maxOf(screenWidthPx, screenHeightPx).toFloat())
    captureWidthPx = (screenWidthPx * scale).toInt().coerceAtLeast(320)
    captureHeightPx = (screenHeightPx * scale).toInt().coerceAtLeast(480)
  }

  private fun startPredictionSyncLoop() {
    predictionSyncJob?.cancel()
    predictionSyncJob =
      serviceScope.launch {
        val uid = Firebase.auth.currentUser?.uid
        if (uid.isNullOrBlank()) return@launch
        repository.observeActiveSession(uid).collectLatest { session ->
          if (session == null) return@collectLatest
          repository.observeSpinsForSession(uid, session.id).collectLatest { spins ->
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
            if (!currentPhy.isSpinInMotion) {
              ScreenWatcherBus.publishPhysics(
                currentPhy.copy(
                  tableTiltDeg = tilt.tiltDeg,
                  tableTiltAzimuthDeg = tilt.azimuthDeg,
                  tableTiltSummary = tilt.summary,
                )
              )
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
        if (!Firebase.auth.currentUser?.uid.isNullOrBlank()) {
          repository.ensureActiveSession()
        }
        var frameCounter = 0
        while (isActive) {
          val cfg = ScreenWatcherBus.config.value
          val state = ScreenWatcherBus.state.value

          if (!state.isRunning || state.isPaused) {
            delay(400L)
            continue
          }

          // Never scan WheelPulse's own screen (prevents self-OCR loops and bogus motion artifacts)
          if (state.isAppInForeground) {
            if (!wasInForegroundOnLastTick) {
              wasInForegroundOnLastTick = true
              motionAnalyzer.reset()
              detector.reset()
              clearFrameBuffer()
              hasPrePredictedCurrentSpin = false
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
            delay(450L)
            continue
          }

          if (wasInForegroundOnLastTick) {
            wasInForegroundOnLastTick = false
            motionAnalyzer.reset()
            detector.reset()
            clearFrameBuffer()
            hasPrePredictedCurrentSpin = false
            delay(650L)
          }

          val fullFrame = captureFullScreenMaskedBitmap()
          if (fullFrame != null) {
            try {
              val latestSnapshot = ScreenWatcherBus.latestPrediction.value
              val physics = motionAnalyzer.analyzeFrame(fullFrame, latestSnapshot)
              ScreenWatcherBus.publishPhysics(physics)
              pushFrameToRingBuffer(fullFrame)

              // Reset pre-spin trigger gate once spin is idle/settled
              if (!physics.isSpinInMotion && physics.spinCyclePhase == SpinCyclePhase.IDLE) {
                hasPrePredictedCurrentSpin = false
              }

              // PRE-SPIN TRIGGER: automatically analyze 3 motion frames & predict BEFORE the ball lands!
              val bufferedCount = synchronized(frameBufferLock) { frameRingBuffer.size }
              val now = System.currentTimeMillis()
              if (
                cfg.autoPredictBeforeDrop &&
                  !hasPrePredictedCurrentSpin &&
                  bufferedCount >= 2 &&
                  (physics.spinCyclePhase == SpinCyclePhase.PRE_DROP_DECEL ||
                    (physics.spinCyclePhase == SpinCyclePhase.FAST_ORBIT && physics.estimatedBallRpm > 4.0)) &&
                  now - lastAutoPreSpinTriggerMs >= AUTO_PRESPIN_COOLDOWN_MS &&
                  aiRefreshJob?.isActive != true
              ) {
                hasPrePredictedCurrentSpin = true
                lastAutoPreSpinTriggerMs = now
                ScreenWatcherBus.updateState {
                  it.copy(statusMessage = "Spin detected (${String.format("%.1f", physics.estimatedBallRpm)} RPM) · Predicting BEFORE drop…")
                }
                triggerAiScreenScan(isPreSpinTrigger = true)
              }

              frameCounter++
              if (frameCounter % 2 == 0) {
                runOcrDetectionOnFrame(fullFrame, cfg, physics)
              } else {
                withContext(Dispatchers.Main) {
                  updateUiSurfaces(
                    ScreenWatcherBus.state.value,
                    latestSnapshot,
                    ScreenWatcherBus.aiState.value,
                    physics,
                  )
                }
              }
            } catch (_: Throwable) {
              // Skip transient frame error cleanly
            }
          }

          delay(450L)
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
      val recognized = recognizeText(cropped)
      if (NumberOcrParser.looksLikeSelfUi(recognized.text)) {
        return
      }

      val uid = Firebase.auth.currentUser?.uid
      val activeSession =
        if (!uid.isNullOrBlank()) repository.observeActiveSession(uid).first() else null
      val allowDoubleZero = activeSession?.wheelType == WheelType.AMERICAN

      val scaleX = screenWidthPx.toFloat() / fullFrame.width.toFloat()
      val scaleY = screenHeightPx.toFloat() / fullFrame.height.toFloat()

      val elements =
        recognized.textBlocks.flatMap { block ->
          block.lines.flatMap { line ->
            line.elements.mapNotNull { el ->
              val box = el.boundingBox ?: return@mapNotNull null
              OcrTextElement(
                text = el.text,
                left = (box.left + left) * scaleX,
                top = (box.top + top) * scaleY,
                right = (box.right + left) * scaleX,
                bottom = (box.bottom + top) * scaleY,
              )
            }
          }
        }

      val excl = ScreenWatcherBus.hudExclusionRect
      val tokens =
        NumberOcrParser.parseElements(
          elements = elements,
          allowDoubleZero = allowDoubleZero,
          excludeLeft = excl?.left,
          excludeTop = excl?.top,
          excludeRight = excl?.right,
          excludeBottom = excl?.bottom,
          minTopY = screenHeightPx * 0.038f,
        )

      val labelsPreview = tokens.take(6).map { it.displayLabel }
      ScreenWatcherBus.updateState {
        it.copy(
          recentRecognizedLabels = labelsPreview,
          hasOverlayPermission = Settings.canDrawOverlays(this@ScreenWatcherService),
        )
      }

      val newPocketId = detector.onFrame(tokens, cfg.detectionMode)
      if (newPocketId != null && activeSession != null) {
        hasPrePredictedCurrentSpin = false
        repository.logSpin(
          sessionId = activeSession.id,
          pocketId = newPocketId,
          direction = SpinDirection.CW,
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
            statusMessage = "Landed $label · Ready for next spin",
          )
        }

        if (cfg.autoAiOnSpin && !uid.isNullOrBlank()) {
          val updatedSpins = repository.observeActiveSpins(uid).first()
          val snapshot =
            RoulettePredictorEngine.analyze(
              wheelType = activeSession.wheelType,
              spins = updatedSpins,
              activeDirection = SpinDirection.CW,
              includeWalkForward = false,
            )
          refreshAiForecastAsync(snapshot, updatedSpins, physics)
        }
      }
    } finally {
      cropped.recycle()
    }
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

  private fun refreshAiForecastAsync(
    snapshot: PredictionSnapshot,
    spins: List<SpinObservation>,
    physics: PhysicsTelemetrySnapshot,
  ) {
    if (aiRefreshJob?.isActive == true) return
    aiRefreshJob =
      serviceScope.launch {
        ScreenWatcherBus.publishAiState(AiForecastState.Loading)
        try {
          val forecast =
            GeminiPredictorRepository.predictNextSpin(
              context = applicationContext,
              snapshot = snapshot,
              recentSpins = spins,
              physics = physics,
            )
          ScreenWatcherBus.publishAiState(AiForecastState.Ready(forecast))
        } catch (e: TimeoutCancellationException) {
          Log.e(TAG, "AI forecast timed out", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error("Astra AI timed out. Tap Astra Scan to retry.")
          )
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.e(TAG, "AI forecast failed", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error(e.localizedMessage ?: "Astra AI forecast failed.")
          )
        }
      }
  }

  private fun triggerAiScreenScan(isPreSpinTrigger: Boolean) {
    if (aiRefreshJob?.isActive == true) return
    aiRefreshJob =
      serviceScope.launch {
        if (ScreenWatcherBus.state.value.isAppInForeground) {
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error("Switch to your roulette table first, then tap Astra Scan on the floating HUD.")
          )
          return@launch
        }

        val frames = snapshotBufferedFrames().toMutableList()
        if (frames.isEmpty()) {
          captureFullScreenMaskedBitmap()?.let { frames.add(it) }
        }
        if (frames.isEmpty()) {
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error("No screen frame ready yet. Switch to your table & retry.")
          )
          return@launch
        }

        ScreenWatcherBus.publishAiState(AiForecastState.Loading)
        try {
          val uid = Firebase.auth.currentUser?.uid
          val activeSession =
            if (!uid.isNullOrBlank()) repository.observeActiveSession(uid).first() else null
          val wheelType = activeSession?.wheelType ?: WheelType.EUROPEAN
          val existingSpins =
            if (!uid.isNullOrBlank()) repository.observeActiveSpins(uid).first() else emptyList()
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

          var addedCount = 0
          if (activeSession != null && !physics.isSpinInMotion) {
            if (scanResult.visibleHistoryPocketIds.isNotEmpty()) {
              addedCount =
                repository
                  .importVisibleHistory(
                    sessionId = activeSession.id,
                    newestFirstPocketIds = scanResult.visibleHistoryPocketIds,
                    existingOldestFirst = existingSpins,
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
                "Pre-Spin Call #${scanResult.forecast.primaryLabel} · ${String.format("%.1f", physics.estimatedBallRpm)} RPM · ${physics.spinBounceCount} bounces",
            )
          }
          ScreenWatcherBus.publishAiState(AiForecastState.Ready(scanResult.forecast))
        } catch (e: TimeoutCancellationException) {
          Log.e(TAG, "Astra Vision scan timed out", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error("Astra Vision timed out. Tap Astra Scan to retry.")
          )
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.e(TAG, "Astra Vision scan failed", e)
          ScreenWatcherBus.publishAiState(
            AiForecastState.Error(e.localizedMessage ?: "Astra screen scan failed.")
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

  private suspend fun recognizeText(bitmap: Bitmap): Text =
    suspendCancellableCoroutine { cont ->
      val inputImage = InputImage.fromBitmap(bitmap, 0)
      textRecognizer
        .process(inputImage)
        .addOnSuccessListener { result ->
          if (cont.isActive) cont.resume(result)
        }
        .addOnFailureListener { ex ->
          if (cont.isActive) cont.resumeWithException(ex)
        }
    }

  private fun togglePause() {
    ScreenWatcherBus.updateState {
      val nextPaused = !it.isPaused
      it.copy(
        isPaused = nextPaused,
        statusMessage = if (nextPaused) "Screen watcher paused" else "Watching pre-spin speed & bounces",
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
      val uid = Firebase.auth.currentUser?.uid ?: return@launch
      val activeSession = repository.observeActiveSession(uid).first() ?: return@launch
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
      physics.liveKinematicTargetId?.let { GeminiPredictorRepository.formatPocketLabel(it) }
        ?: snapshot?.topPockets?.firstOrNull()?.pocket?.displayLabel
        ?: snapshot?.recommendedCenter?.displayLabel
        ?: "0"

    val title =
      when {
        aiState is AiForecastState.Ready ->
          "PRE-SPIN CALL: ${aiState.forecast.primaryLabel} (${aiState.forecast.confidencePercent}%)"
        state.isPaused -> "WheelPulse Paused · ${state.autoCaughtCount} caught"
        else -> "PRE-SPIN CALL: $preSpinPick · ${physics.estimatedBallSpeedLabel}"
      }

    val body =
      when {
        aiState is AiForecastState.Ready ->
          "${aiState.forecast.ballSpeedAssessment} · ${aiState.forecast.bounceAndAngleAssessment}"
        else ->
          "${physics.spinBounceCount} bounces · ${physics.tableTiltSummary}"
      }

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_launcher_foreground)
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setContentIntent(openIntent)
      .addAction(0, "Astra Scan", aiScanIntent)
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
    runCatching { textRecognizer.close() }
    serviceScope.cancel()
    super.onDestroy()
  }
}
