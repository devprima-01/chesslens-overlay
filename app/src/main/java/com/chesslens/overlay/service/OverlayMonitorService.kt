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
import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.engine.EloProfile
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
import kotlin.math.abs

data class OverlayStatus(
    val running: Boolean = false,
    val boardLocked: Boolean = false,
    val engineName: String = "Stockfish 19",
    val summary: String = "Belum aktif",
    val elo: Int = EloProfile.DEFAULT_ELO,
    val playerSide: PlayerSideMode = PlayerSideMode.AUTO
)

object OverlayServiceState {
    private val _status = MutableStateFlow(OverlayStatus())
    val status: StateFlow<OverlayStatus> = _status

    fun update(status: OverlayStatus) {
        _status.value = status
    }
}

/**
 * Zero-flicker, zero-self-pollution 2-state monitor service:
 * - SCANNING_CLEAN: Arrows are hidden; DirectBoardReader reads 100% unobstructed 64-square frames.
 * - SHOWING_ARROWS: Static arrows are locked against a post-arrow RGB snapshot; ignores single-square
 *   piece selection taps (Tap #1), and clears arrows instantly (<140ms) as soon as >=2 squares change!
 */
class OverlayMonitorService : Service() {

    private enum class MonitorPhase {
        SCANNING_CLEAN,
        SHOWING_ARROWS
    }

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
    @Volatile private var moveTimeMs = 500
    @Volatile private var targetElo = EloProfile.DEFAULT_ELO
    @Volatile private var playerSideMode = PlayerSideMode.AUTO
    @Volatile private var manualSyncRequested = false

    private var lockedBounds: BoardBounds? = null
    private var latestSuggestions: List<MoveSuggestion> = emptyList()
    private var cachedFenForSuggestions: String? = null
    private var cachedSuggestionsForFen: List<MoveSuggestion> = emptyList()

    @Volatile private var monitorPhase = MonitorPhase.SCANNING_CLEAN
    @Volatile private var arrowSnapshotDueAtMs = 0L
    private var postArrowSnapshot: Array<FloatArray>? = null

    private var monitorJob: Job? = null
    private var analyzeJob: Job? = null
    private var lastStatusLabel = "Cari papan..."

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        stockfish = StockfishEngine(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_SETTINGS -> {
                val newAuto = intent.getBooleanExtra(EXTRA_AUTO_MODE, autoMode)
                val newTime = intent.getIntExtra(EXTRA_MOVE_TIME_MS, moveTimeMs)
                val newElo = intent.getIntExtra(EXTRA_TARGET_ELO, targetElo)
                val newSide = PlayerSideMode.fromName(intent.getStringExtra(EXTRA_PLAYER_SIDE) ?: playerSideMode.name)
                applySettingsLive(newAuto, newTime, newElo, newSide)
                return START_NOT_STICKY
            }
        }

        autoMode = intent?.getBooleanExtra(EXTRA_AUTO_MODE, OverlaySettings.isAutoMode(this)) ?: true
        moveTimeMs = intent?.getIntExtra(EXTRA_MOVE_TIME_MS, OverlaySettings.getMoveTimeMs(this)) ?: 500
        targetElo = EloProfile.clamp(intent?.getIntExtra(EXTRA_TARGET_ELO, OverlaySettings.getTargetElo(this)) ?: EloProfile.DEFAULT_ELO)
        playerSideMode = PlayerSideMode.fromName(intent?.getStringExtra(EXTRA_PLAYER_SIDE) ?: OverlaySettings.getPlayerSide(this).name)

        stockfish.setTargetElo(targetElo)
        applyForcedOrientation()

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

    private fun applySettingsLive(newAuto: Boolean, newTime: Int, newElo: Int, newSide: PlayerSideMode) {
        val eloChanged = newElo != targetElo
        val sideChanged = newSide != playerSideMode

        autoMode = newAuto
        moveTimeMs = newTime
        targetElo = EloProfile.clamp(newElo)
        playerSideMode = newSide

        OverlaySettings.setAutoMode(this, autoMode)
        OverlaySettings.setMoveTimeMs(this, moveTimeMs)
        OverlaySettings.setTargetElo(this, targetElo)
        OverlaySettings.setPlayerSide(this, playerSideMode)

        stockfish.setTargetElo(targetElo)

        if (sideChanged) {
            applyForcedOrientation()
            cachedFenForSuggestions = null
            switchToCleanScan()
            manualSyncRequested = true
            updateUiStatus("Sync ${playerSideMode.displayLabel}...")
        } else if (eloChanged) {
            cachedFenForSuggestions = null
            stateTracker.game?.let { evaluateTurnState(it) }
            updateUiStatus(lastStatusLabel)
        } else {
            updateUiStatus(lastStatusLabel)
        }
    }

    private fun applyForcedOrientation() {
        val forced: Boolean? = when (playerSideMode) {
            PlayerSideMode.WHITE -> false
            PlayerSideMode.BLACK -> true
            PlayerSideMode.AUTO -> null
        }
        stateTracker.setForcedOrientation(forced)
    }

    private fun resolvePlayerSide(): PieceColor = when (playerSideMode) {
        PlayerSideMode.WHITE -> PieceColor.WHITE
        PlayerSideMode.BLACK -> PieceColor.BLACK
        PlayerSideMode.AUTO -> if (stateTracker.isFlipped) PieceColor.BLACK else PieceColor.WHITE
    }

    private fun preferredSideOrNull(): PieceColor? = when (playerSideMode) {
        PlayerSideMode.WHITE -> PieceColor.WHITE
        PlayerSideMode.BLACK -> PieceColor.BLACK
        PlayerSideMode.AUTO -> null
    }

    private fun isMyTurn(game: ChessGame?): Boolean {
        if (game == null) return false
        return game.sideToMove == resolvePlayerSide()
    }

    private fun setupOverlays() {
        if (arrowOverlayView != null) return

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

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

        val controlParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = OverlaySettings.getPillX(this@OverlayMonitorService)
            y = OverlaySettings.getPillY(this@OverlayMonitorService)
        }

        floatingControlView = FloatingControlView(
            context = this,
            windowManager = windowManager,
            layoutParams = controlParams,
            onScanClick = {
                analyzeJob?.cancel()
                stockfish.interruptSearch()
                cachedFenForSuggestions = null
                switchToCleanScan()
                stateTracker.reset()
                applyForcedOrientation()
                manualSyncRequested = true
                updateUiStatus("Sync posisi...")
            },
            onToggleAutoClick = {
                autoMode = !autoMode
                OverlaySettings.setAutoMode(this, autoMode)
                updateUiStatus(if (autoMode) "Scan AUTO" else "Scan 1-TAP")
            },
            onSideSelected = { sideMode ->
                applySettingsLive(autoMode, moveTimeMs, targetElo, sideMode)
            },
            onEloChanged = { newElo ->
                applySettingsLive(autoMode, moveTimeMs, newElo, playerSideMode)
            },
            onToggleVisibleClick = {
                arrowsVisible = !arrowsVisible
                refreshOverlay()
                updateUiStatus(lastStatusLabel)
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

        captureScale = if (screenW >= 960) 2 else 1
        val capW = (screenW / captureScale).coerceAtLeast(360)
        val capH = (screenH / captureScale).coerceAtLeast(540)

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
            stockfish.setTargetElo(targetElo)
            updateUiStatus("Cari papan...")

            var tick = 0
            while (isActive) {
                delay(140L)
                if (!autoMode && !manualSyncRequested) continue

                val isManual = manualSyncRequested
                if (isManual) {
                    manualSyncRequested = false
                    switchToCleanScan()
                    delay(120L)
                }

                val frame = captureLatestFrame() ?: continue
                tick++

                // ===== PHASE 2: SHOWING_ARROWS (Zero-flicker post-arrow snapshot watch) =====
                if (monitorPhase == MonitorPhase.SHOWING_ARROWS && !isManual) {
                    val bounds = lockedBounds
                    if (bounds == null) {
                        switchToCleanScan()
                        continue
                    }

                    // Periodic board validity check (handles browser scrolling / switching tabs)
                    if (tick % 8 == 0 && !boardDetector.isStillValid(frame, bounds)) {
                        lockedBounds = null
                        stateTracker.reset()
                        applyForcedOrientation()
                        switchToCleanScan()
                        updateUiStatus("Cari papan...")
                        continue
                    }

                    val now = System.currentTimeMillis()
                    if (now < arrowSnapshotDueAtMs) {
                        continue
                    }

                    val currentSnap = extract64SquareRgbSnapshot(frame, bounds)
                    val refSnap = postArrowSnapshot
                    if (refSnap == null) {
                        postArrowSnapshot = currentSnap
                        continue
                    }

                    // Count how many squares changed meaningfully relative to the static arrowed screen.
                    // Tap #1 (selecting 1 piece) changes at most 1 square -> arrows stay rock-solid!
                    // Playing any move (even right under Arrow #1) changes >=2 squares (from & to)!
                    val changedSquares = countChangedSquares(refSnap, currentSnap, threshold = 18.5f)
                    if (changedSquares >= 2) {
                        analyzeJob?.cancel()
                        stockfish.interruptSearch()
                        switchToCleanScan()
                        // Wait 120ms so VirtualDisplay flushes the hidden arrows before clean 64-square reading
                        delay(120L)
                    }
                    continue
                }

                // ===== PHASE 1: SCANNING_CLEAN (100% arrow-free & badge-free board frames!) =====
                val currentBounds = lockedBounds
                val needDetect = when {
                    currentBounds == null -> true
                    isManual -> true
                    tick % 8 == 0 -> !boardDetector.isStillValid(frame, currentBounds)
                    else -> false
                }

                if (needDetect) {
                    val detected = boardDetector.detect(frame)
                    if (detected != null) {
                        val moved = currentBounds == null ||
                            abs(detected.left - currentBounds.left) > 4f ||
                            abs(detected.top - currentBounds.top) > 4f ||
                            abs(detected.size - currentBounds.size) > 4f
                        lockedBounds = detected
                        if (moved) {
                            switchToCleanScan()
                            refreshOverlay()
                        }
                    } else if (currentBounds != null) {
                        lockedBounds = null
                        stateTracker.reset()
                        applyForcedOrientation()
                        switchToCleanScan()
                        updateUiStatus("Cari papan...")
                        continue
                    }
                }

                val bounds = lockedBounds
                if (bounds == null) {
                    updateUiStatus("Cari papan...")
                    continue
                }

                var event = stateTracker.processFrame(frame, bounds, preferredSideOrNull())
                if (isManual && event is TrackerEvent.BoardChanging) {
                    delay(90L)
                    val confirmFrame = captureLatestFrame() ?: frame
                    event = stateTracker.processFrame(confirmFrame, bounds, preferredSideOrNull())
                }

                when (event) {
                    is TrackerEvent.BoardChanging -> {
                        analyzeJob?.cancel()
                        stockfish.interruptSearch()
                        clearArrowsOnly()
                    }
                    is TrackerEvent.GameStarted -> {
                        clearArrowsOnly()
                        evaluateTurnState(event.game, forcePlayerTurn = isManual)
                    }
                    is TrackerEvent.MoveDetected -> {
                        clearArrowsOnly()
                        evaluateTurnState(event.game, forcePlayerTurn = isManual)
                    }
                    is TrackerEvent.WaitingForStart -> {
                        updateUiStatus("Cari bidak...")
                        refreshOverlay()
                    }
                    is TrackerEvent.NoChange -> {
                        val g = stateTracker.game
                        if (isManual && g != null) {
                            evaluateTurnState(g, forcePlayerTurn = true)
                        } else if (g != null && isMyTurn(g) && latestSuggestions.isEmpty() && analyzeJob?.isActive != true) {
                            // User tapped 2 squares without moving a piece -> restore cached suggestions instantly!
                            val fen = g.toFen()
                            if (fen == cachedFenForSuggestions && cachedSuggestionsForFen.isNotEmpty()) {
                                showFinalSuggestions(cachedSuggestionsForFen)
                            } else {
                                evaluateTurnState(g)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun evaluateTurnState(game: ChessGame, forcePlayerTurn: Boolean = false) {
        val mySide = resolvePlayerSide()
        if (forcePlayerTurn && game.sideToMove != mySide && !game.isKingInCheck(game.sideToMove)) {
            game.sideToMove = mySide
        }

        if (game.sideToMove != mySide) {
            analyzeJob?.cancel()
            stockfish.interruptSearch()
            switchToCleanScan()
            updateUiStatus("Giliran lawan...")
            return
        }

        clearArrowsOnly()
        updateUiStatus("Analisis...")
        triggerStockfish(game.toFen())
    }

    private fun triggerStockfish(fen: String) {
        analyzeJob?.cancel()
        stockfish.interruptSearch()
        analyzeJob = serviceScope.launch {
            val finalMoves = stockfish.analyze(fen, moveTimeMs) { progressMoves ->
                val currentGame = stateTracker.game
                if (!isMyTurn(currentGame)) {
                    switchToCleanScan()
                    return@analyze
                }
                latestSuggestions = progressMoves
                val top = progressMoves.firstOrNull()
                if (top != null) {
                    updateUiStatus("${top.uciMove} • ${top.winPercent}%")
                }
                refreshOverlay()
            }

            val currentGame = stateTracker.game
            if (isMyTurn(currentGame) && finalMoves.isNotEmpty()) {
                cachedFenForSuggestions = fen
                cachedSuggestionsForFen = finalMoves
                showFinalSuggestions(finalMoves)
            }
        }
    }

    private fun showFinalSuggestions(moves: List<MoveSuggestion>) {
        latestSuggestions = moves
        postArrowSnapshot = null
        arrowSnapshotDueAtMs = System.currentTimeMillis() + 240L
        monitorPhase = MonitorPhase.SHOWING_ARROWS
        val top = moves.firstOrNull()
        if (top != null) {
            updateUiStatus("${top.uciMove} • ${top.winPercent}%")
        }
        refreshOverlay()
    }

    private fun switchToCleanScan() {
        monitorPhase = MonitorPhase.SCANNING_CLEAN
        postArrowSnapshot = null
        clearArrowsOnly()
    }

    private fun clearArrowsOnly() {
        if (latestSuggestions.isNotEmpty()) {
            latestSuggestions = emptyList()
            refreshOverlay()
        }
    }

    /**
     * Captures a compact 9-point RGB vector (27 floats) inside the middle 56% of each of the 64 squares.
     */
    private fun extract64SquareRgbSnapshot(frame: RgbFrame, bounds: BoardBounds): Array<FloatArray> {
        val cell = bounds.cellSize
        val w = frame.width
        val h = frame.height
        val offsets = floatArrayOf(0.24f, 0.50f, 0.76f)
        return Array(64) { idx ->
            val vr = idx / 8
            val vc = idx % 8
            val x0 = bounds.left + vc * cell
            val y0 = bounds.top + vr * cell
            val vec = FloatArray(27)
            var k = 0
            for (oy in offsets) {
                val py = (y0 + cell * oy).toInt().coerceIn(0, h - 1)
                for (ox in offsets) {
                    val px = (x0 + cell * ox).toInt().coerceIn(0, w - 1)
                    vec[k++] = frame.r(px, py).toFloat()
                    vec[k++] = frame.g(px, py).toFloat()
                    vec[k++] = frame.b(px, py).toFloat()
                }
            }
            vec
        }
    }

    private fun countChangedSquares(a: Array<FloatArray>, b: Array<FloatArray>, threshold: Float): Int {
        var changed = 0
        for (sq in 0 until 64) {
            val va = a[sq]
            val vb = b[sq]
            var diffSum = 0f
            for (i in va.indices) {
                diffSum += abs(va[i] - vb[i])
            }
            // Average per-channel RGB delta across the 9 interior sample points
            val meanDiff = diffSum / va.size
            if (meanDiff >= threshold) {
                changed++
            }
        }
        return changed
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
            visible = arrowsVisible,
            myTurn = isMyTurn(stateTracker.game)
        )
    }

    private fun updateUiStatus(label: String) {
        lastStatusLabel = label
        val locked = lockedBounds != null
        val preview = stateTracker.renderVisualBoardPreview()
        floatingControlView?.updateState(
            label = label,
            boardLocked = locked,
            autoMode = autoMode,
            visible = arrowsVisible,
            sideMode = playerSideMode,
            elo = targetElo,
            engineName = stockfish.engineName,
            boardPreview = preview,
            suggestions = latestSuggestions
        )
        OverlayServiceState.update(
            OverlayStatus(
                running = true,
                boardLocked = locked,
                engineName = stockfish.engineName,
                summary = label,
                elo = targetElo,
                playerSide = playerSideMode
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
            .setContentTitle("ChessLens v1.3 Aktif (Elo $targetElo)")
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
        stockfish.interruptSearch()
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

        OverlayServiceState.update(
            OverlayStatus(
                running = false,
                summary = "Tidak aktif",
                elo = targetElo,
                playerSide = playerSideMode
            )
        )
    }

    companion object {
        private const val TAG = "OverlayMonitorService"
        private const val CHANNEL_ID = "chesslens_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_STOP = "com.chesslens.overlay.ACTION_STOP"
        const val ACTION_UPDATE_SETTINGS = "com.chesslens.overlay.ACTION_UPDATE_SETTINGS"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_AUTO_MODE = "extra_auto_mode"
        const val EXTRA_MOVE_TIME_MS = "extra_move_time_ms"
        const val EXTRA_TARGET_ELO = "extra_target_elo"
        const val EXTRA_PLAYER_SIDE = "extra_player_side"
    }
}
