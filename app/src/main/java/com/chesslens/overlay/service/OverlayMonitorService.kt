package com.chesslens.overlay.service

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
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.chesslens.overlay.MainActivity
import com.chesslens.overlay.engine.MoveSuggestion
import com.chesslens.overlay.engine.StockfishEngine
import com.chesslens.overlay.overlay.ArrowOverlayView
import com.chesslens.overlay.overlay.FloatingControlView
import com.chesslens.overlay.vision.BoardBounds
import com.chesslens.overlay.vision.BoardDetector
import com.chesslens.overlay.vision.BoardStateTracker
import com.chesslens.overlay.vision.RgbFrame
import com.chesslens.overlay.vision.TrackerEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class OverlayStatus(
    val running: Boolean = false,
    val boardLocked: Boolean = false,
    val engineName: String = "Stockfish 19",
    val summary: String = "Belum aktif"
)

object OverlayServiceState {
    private val _status = MutableStateFlow(OverlayStatus())
    val status: StateFlow<OverlayStatus> = _status

    fun update(status: OverlayStatus) {
        _status.value = status
    }
}

/**
 * Foreground service that captures the live Android screen (Chrome, Brave, or any app) via MediaProjection,
 * auto-detects chessboards and game starts, runs bundled Stockfish 19 UCI, and draws 3 floating arrows.
 */
class OverlayMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var windowManager: WindowManager
    private lateinit var stockfish: StockfishEngine
    private val boardDetector = BoardDetector()
    private val stateTracker = BoardStateTracker()

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var arrowOverlayView: ArrowOverlayView? = null
    private var floatingControlView: FloatingControlView? = null

    private var captureScale = 2
    private var screenW = 1080
    private var screenH = 2400

    @Volatile private var autoMode = true
    @Volatile private var arrowsVisible = true
    @Volatile private var moveTimeMs = 700
    @Volatile private var manualScanRequested = false
    @Volatile private var forceRedetectRequested = false

    private var lockedBounds: BoardBounds? = null
    private var latestSuggestions: List<MoveSuggestion> = emptyList()
    private var monitorJob: Job? = null
    private var analyzeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        stockfish = StockfishEngine(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        autoMode = intent?.getBooleanExtra(EXTRA_AUTO_MODE, true) ?: true
        moveTimeMs = intent?.getIntExtra(EXTRA_MOVE_TIME_MS, 700) ?: 700

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification("Memantau layar untuk papan catur...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        setupOverlays()
        setupMediaProjection(resultCode, resultData)
        startMonitoringLoop()

        return START_NOT_STICKY
    }

    private fun setupOverlays() {
        if (arrowOverlayView != null) return

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 1. Full-screen transparent click-through arrow layer
        val arrowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        arrowOverlayView = ArrowOverlayView(this)
        windowManager.addView(arrowOverlayView, arrowParams)

        // 2. Draggable floating control bar
        val controlParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 110
        }

        floatingControlView = FloatingControlView(
            context = this,
            windowManager = windowManager,
            layoutParams = controlParams,
            onScanClick = {
                forceRedetectRequested = true
                manualScanRequested = true
                updateUiStatus("Memindai papan...")
            },
            onToggleAutoClick = {
                autoMode = !autoMode
                updateUiStatus(if (autoMode) "Mode Auto aktif" else "Mode 1-Ketuk aktif")
            },
            onFlipClick = {
                stateTracker.setOrientation(!stateTracker.isFlipped)
                refreshOverlay()
                stateTracker.game?.let { triggerStockfish(it.toFen()) }
            },
            onToggleVisibleClick = {
                arrowsVisible = !arrowsVisible
                refreshOverlay()
            },
            onCloseClick = { stopSelf() }
        )
        windowManager.addView(floatingControlView, controlParams)
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenW = metrics.widthPixels
        screenH = metrics.heightPixels
        val density = metrics.densityDpi

        // Capture at 0.5x scale for low CPU/battery while preserving exact aspect ratio
        captureScale = if (screenW >= 900) 2 else 1
        val capW = (screenW / captureScale).coerceAtLeast(320)
        val capH = (screenH / captureScale).coerceAtLeast(480)

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, data)
        mediaProjection = projection

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, mainHandler)

        val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        virtualDisplay = projection.createVirtualDisplay(
            "ChessLensCapture",
            capW,
            capH,
            density / captureScale,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )
    }

    private fun startMonitoringLoop() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            stockfish.start()
            OverlayServiceState.update(
                OverlayStatus(
                    running = true,
                    boardLocked = false,
                    engineName = stockfish.engineName,
                    summary = "Memantau layar (${stockfish.engineName})..."
                )
            )
            updateUiStatus("Cari papan...")

            var tick = 0
            while (isActive) {
                delay(450L)
                if (!autoMode && !manualScanRequested) continue

                val isManual = manualScanRequested
                manualScanRequested = false

                val frame = captureLatestFrame() ?: continue
                tick++

                // Detect board if not locked yet, periodically re-verify (handles browser scrolling), or on manual tap
                val needDetect = lockedBounds == null || forceRedetectRequested || (tick % 8 == 0)
                forceRedetectRequested = false

                if (needDetect) {
                    val detected = boardDetector.detect(frame)
                    if (detected != null) {
                        val movedSignificantly = lockedBounds == null ||
                            kotlin.math.abs(detected.left - lockedBounds!!.left) > 8f ||
                            kotlin.math.abs(detected.top - lockedBounds!!.top) > 8f ||
                            kotlin.math.abs(detected.size - lockedBounds!!.size) > 8f
                        lockedBounds = detected
                        if (movedSignificantly) {
                            refreshOverlay()
                        }
                    } else if (lockedBounds != null && isManual) {
                        lockedBounds = null
                        latestSuggestions = emptyList()
                        stateTracker.reset()
                        refreshOverlay()
                        updateUiStatus("Papan tidak terdeteksi")
                        continue
                    }
                }

                val bounds = lockedBounds
                if (bounds == null) {
                    updateUiStatus("Cari papan...")
                    continue
                }

                when (val event = stateTracker.processFrame(frame, bounds)) {
                    is TrackerEvent.GameStarted -> {
                        val sideLabel = if (event.isFlipped) "Hitam" else "Putih"
                        updateUiStatus("Mulai ($sideLabel)")
                        triggerStockfish(event.game.toFen())
                    }
                    is TrackerEvent.MoveDetected -> {
                        updateUiStatus("Analisis ${event.lastMove.toUci()}...")
                        triggerStockfish(event.game.toFen())
                    }
                    is TrackerEvent.WaitingForStart -> {
                        if (isManual) {
                            updateUiStatus("Papan terkunci • tunggu start")
                        } else {
                            updateUiStatus("Papan terdeteksi")
                        }
                        refreshOverlay()
                    }
                    is TrackerEvent.NoChange -> {
                        if (isManual) {
                            stateTracker.game?.let { triggerStockfish(it.toFen()) }
                        }
                    }
                }
            }
        }
    }

    private fun triggerStockfish(fen: String) {
        analyzeJob?.cancel()
        analyzeJob = serviceScope.launch {
            stockfish.analyze(fen, moveTimeMs) { moves ->
                latestSuggestions = moves
                val top = moves.firstOrNull()
                if (top != null) {
                    updateUiStatus("${top.uciMove} • ${top.winPercent}%")
                }
                refreshOverlay()
            }
        }
    }

    private fun captureLatestFrame(): RgbFrame? {
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "acquireLatestImage error", e)
            null
        } ?: return null

        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val bmpW = image.width + rowPadding / pixelStride
            val bitmap = Bitmap.createBitmap(bmpW, image.height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(buffer)
            val cropped = if (bmpW != image.width) {
                Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height).also { bitmap.recycle() }
            } else {
                bitmap
            }
            val rgb = RgbFrame.fromBitmap(cropped)
            cropped.recycle()
            rgb
        } catch (e: Exception) {
            Log.e(TAG, "Failed converting captured frame", e)
            null
        } finally {
            image.close()
        }
    }

    private fun refreshOverlay() {
        val scaledBounds = lockedBounds?.let { b ->
            BoardBounds(
                left = b.left * captureScale,
                top = b.top * captureScale,
                size = b.size * captureScale,
                confidence = b.confidence
            )
        }
        arrowOverlayView?.updateOverlay(
            bounds = scaledBounds,
            flipped = stateTracker.isFlipped,
            moves = latestSuggestions,
            visible = arrowsVisible
        )
    }

    private fun updateUiStatus(label: String) {
        val locked = lockedBounds != null
        floatingControlView?.updateStatus(label, locked, autoMode, arrowsVisible)
        OverlayServiceState.update(
            OverlayStatus(
                running = true,
                boardLocked = locked,
                engineName = stockfish.engineName,
                summary = label
            )
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ChessLens Floating Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayMonitorService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ChessLens Aktif")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Berhenti", stopIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        monitorJob?.cancel()
        analyzeJob?.cancel()
        serviceScope.launch { stockfish.stop() }
        serviceScope.cancel()

        try {
            arrowOverlayView?.let { windowManager.removeView(it) }
        } catch (_: Exception) {
        }
        try {
            floatingControlView?.let { windowManager.removeView(it) }
        } catch (_: Exception) {
        }
        arrowOverlayView = null
        floatingControlView = null

        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()

        OverlayServiceState.update(OverlayStatus(running = false, summary = "Tidak aktif"))
    }

    companion object {
        private const val TAG = "OverlayMonitorService"
        private const val CHANNEL_ID = "chesslens_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_STOP = "com.chesslens.overlay.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_AUTO_MODE = "extra_auto_mode"
        const val EXTRA_MOVE_TIME_MS = "extra_move_time_ms"
    }
}
