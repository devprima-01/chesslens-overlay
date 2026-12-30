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
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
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
import com.chesslens.overlay.gambit.GambitBook
import com.chesslens.overlay.gambit.GambitBookHit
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

data class OverlayStatus(
    val running: Boolean = false,
    val boardLocked: Boolean = false,
    val boxPinned: Boolean = false,
    val engineName: String = "Stockfish 19",
    val summary: String = "Belum aktif",
    val elo: Int = EloProfile.DEFAULT_ELO,
    val playerSide: PlayerSideMode = PlayerSideMode.AUTO,
    val gambitId: String = GambitBook.NONE_ID,
    val playStyle: PlayStyleMode = PlayStyleMode.NORMAL,
    val minimalHud: Boolean = true,
    val hudOpacity: Int = 35
)

object OverlayServiceState {
    private val _status = MutableStateFlow(OverlayStatus())
    val status: StateFlow<OverlayStatus> = _status

    fun update(status: OverlayStatus) {
        _status.value = status
    }
}

/**
 * ChessLens v2.2 Ultra-Responsive Monitor Service:
 * - Minimalist Translucent Diamond Orb (`❖`) with 1-tap ON/OFF & adjustable opacity (15%–100%).
 * - Event-driven `OnImageAvailableListener` + 80ms stationarity proof (`lastCapturedFrame`).
 * - Hybrid 56-Gambit Book (<1ms instant ★ GAMBIT arrow) + Mikhail Tal Attacking Mode (`🔥 TAL`) + Stockfish 19 NNUE.
 * - Optional `🔒 Kunci Kotak` (`boxPinned`) for 0.0ms board-detection overhead.
 */
class OverlayMonitorService : Service() {

    private enum class MonitorPhase {
        SCANNING_CLEAN,
        SHOWING_ARROWS
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val frameSignal = Channel<Unit>(Channel.CONFLATED)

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

    // Double-buffered pixel arrays for zero-Bitmap, zero-GC frame reads
    private var pixelBufA: IntArray? = null
    private var pixelBufB: IntArray? = null
    private var useBufA = true
    private var lastCapturedFrame: RgbFrame? = null

    @Volatile private var autoMode = true
    @Volatile private var arrowsVisible = true
    @Volatile private var boxPinned = false
    @Volatile private var moveTimeMs = 350
    @Volatile private var targetElo = EloProfile.DEFAULT_ELO
    @Volatile private var playerSideMode = PlayerSideMode.AUTO
    @Volatile private var activeGambitId = GambitBook.NONE_ID
    @Volatile private var playStyleMode = PlayStyleMode.NORMAL
    @Volatile private var minimalHudMode = true
    @Volatile private var hudOpacityPercent = 35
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
        captureThread = HandlerThread("ChessLensFrameThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)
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
                val newGambit = intent.getStringExtra(EXTRA_GAMBIT_ID) ?: activeGambitId
                val newStyle = PlayStyleMode.fromName(intent.getStringExtra(EXTRA_PLAY_STYLE) ?: playStyleMode.name)
                val newMinimal = intent.getBooleanExtra(EXTRA_MINIMAL_HUD, minimalHudMode)
                val newOpacity = intent.getIntExtra(EXTRA_HUD_OPACITY, hudOpacityPercent)
                applySettingsLive(newAuto, newTime, newElo, newSide, newGambit, newStyle, newMinimal, newOpacity)
                return START_NOT_STICKY
            }
        }

        autoMode = intent?.getBooleanExtra(EXTRA_AUTO_MODE, OverlaySettings.isAutoMode(this)) ?: true
        moveTimeMs = intent?.getIntExtra(EXTRA_MOVE_TIME_MS, OverlaySettings.getMoveTimeMs(this)) ?: 350
        targetElo = EloProfile.clamp(intent?.getIntExtra(EXTRA_TARGET_ELO, OverlaySettings.getTargetElo(this)) ?: EloProfile.DEFAULT_ELO)
        playerSideMode = PlayerSideMode.fromName(intent?.getStringExtra(EXTRA_PLAYER_SIDE) ?: OverlaySettings.getPlayerSide(this).name)
        activeGambitId = intent?.getStringExtra(EXTRA_GAMBIT_ID) ?: OverlaySettings.getGambitId(this)
        playStyleMode = PlayStyleMode.fromName(intent?.getStringExtra(EXTRA_PLAY_STYLE) ?: OverlaySettings.getPlayStyle(this).name)
        minimalHudMode = intent?.getBooleanExtra(EXTRA_MINIMAL_HUD, OverlaySettings.isMinimalHud(this)) ?: true
        hudOpacityPercent = (intent?.getIntExtra(EXTRA_HUD_OPACITY, OverlaySettings.getHudOpacity(this)) ?: 35).coerceIn(15, 100)
        boxPinned = OverlaySettings.isBoxLocked(this)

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

        val notification = buildNotification("Memantau papan catur secara instan...")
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

    private fun applySettingsLive(
        newAuto: Boolean,
        newTime: Int,
        newElo: Int,
        newSide: PlayerSideMode,
        newGambitId: String,
        newPlayStyle: PlayStyleMode = playStyleMode,
        newMinimalHud: Boolean = minimalHudMode,
        newHudOpacity: Int = hudOpacityPercent
    ) {
        val eloChanged = newElo != targetElo
        val gambitChanged = newGambitId != activeGambitId
        val styleChanged = newPlayStyle != playStyleMode
        val visualChanged = newMinimalHud != minimalHudMode || newHudOpacity.coerceIn(15, 100) != hudOpacityPercent

        // If user selected a specific White/Black gambit while side is mismatched, auto-align side!
        val gambitDef = GambitBook.findById(newGambitId)
        val resolvedSide = if (gambitChanged && gambitDef != null) {
            if (gambitDef.color == PieceColor.WHITE) PlayerSideMode.WHITE else PlayerSideMode.BLACK
        } else {
            newSide
        }
        val sideChanged = resolvedSide != playerSideMode

        autoMode = newAuto
        moveTimeMs = newTime
        targetElo = EloProfile.clamp(newElo)
        playerSideMode = resolvedSide
        activeGambitId = newGambitId
        playStyleMode = newPlayStyle
        minimalHudMode = newMinimalHud
        hudOpacityPercent = newHudOpacity.coerceIn(15, 100)

        OverlaySettings.setAutoMode(this, autoMode)
        OverlaySettings.setMoveTimeMs(this, moveTimeMs)
        OverlaySettings.setTargetElo(this, targetElo)
        OverlaySettings.setPlayerSide(this, playerSideMode)
        OverlaySettings.setGambitId(this, activeGambitId)
        OverlaySettings.setPlayStyle(this, playStyleMode)
        OverlaySettings.setMinimalHud(this, minimalHudMode)
        OverlaySettings.setHudOpacity(this, hudOpacityPercent)

        stockfish.setTargetElo(targetElo)
        if (visualChanged) {
            refreshOverlay()
        }

        if (sideChanged) {
            applyForcedOrientation()
            cachedFenForSuggestions = null
            switchToCleanScan()
            manualSyncRequested = true
            frameSignal.trySend(Unit)
            updateUiStatus("Sync ${playerSideMode.displayLabel}...")
        } else if (eloChanged || gambitChanged || styleChanged) {
            cachedFenForSuggestions = null
            val g = stateTracker.game
            if (g != null && arrowsVisible) {
                evaluateTurnState(g)
            } else {
                val label = when {
                    styleChanged && playStyleMode == PlayStyleMode.MIKHAIL_TAL -> "🔥 Mode Mikhail Tal"
                    gambitDef != null -> "★ ${gambitDef.name}"
                    else -> lastStatusLabel
                }
                updateUiStatus(label)
            }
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
                boardDetector.clearCache()
                if (!boxPinned) lockedBounds = null
                switchToCleanScan()
                stateTracker.reset()
                applyForcedOrientation()
                manualSyncRequested = true
                frameSignal.trySend(Unit)
                updateUiStatus("Sync kilat...")
            },
            onToggleAutoClick = {
                autoMode = !autoMode
                OverlaySettings.setAutoMode(this, autoMode)
                updateUiStatus(if (autoMode) "Scan AUTO" else "Scan 1-TAP")
            },
            onToggleBoxLockClick = {
                if (lockedBounds == null && !boxPinned) {
                    manualSyncRequested = true
                    frameSignal.trySend(Unit)
                    updateUiStatus("Cari kotak dulu...")
                } else {
                    boxPinned = !boxPinned
                    OverlaySettings.setBoxLocked(this, boxPinned)
                    refreshOverlay()
                    updateUiStatus(if (boxPinned) "Kotak dikunci 🔒" else "Kotak otomatis 🔓")
                }
            },
            onSideSelected = { sideMode ->
                applySettingsLive(autoMode, moveTimeMs, targetElo, sideMode, activeGambitId, playStyleMode)
            },
            onEloChanged = { newElo ->
                applySettingsLive(autoMode, moveTimeMs, newElo, playerSideMode, activeGambitId, playStyleMode)
            },
            onGambitChanged = { newGambitId ->
                applySettingsLive(autoMode, moveTimeMs, targetElo, playerSideMode, newGambitId, playStyleMode)
            },
            onPlayStyleChanged = { newPlayStyle ->
                applySettingsLive(autoMode, moveTimeMs, targetElo, playerSideMode, activeGambitId, newPlayStyle)
            },
            onMinimalHudChanged = { newMinimal ->
                applySettingsLive(autoMode, moveTimeMs, targetElo, playerSideMode, activeGambitId, playStyleMode, newMinimal, hudOpacityPercent)
            },
            onHudOpacityChanged = { newOpacity ->
                applySettingsLive(autoMode, moveTimeMs, targetElo, playerSideMode, activeGambitId, playStyleMode, minimalHudMode, newOpacity)
            },
            onOpenAppClick = {
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            },
            onToggleVisibleClick = {
                arrowsVisible = !arrowsVisible
                if (!arrowsVisible) {
                    analyzeJob?.cancel()
                    stockfish.interruptSearch()
                    switchToCleanScan()
                    refreshOverlay()
                    updateUiStatus("OFF (Jeda)")
                } else {
                    cachedFenForSuggestions = null
                    manualSyncRequested = true
                    frameSignal.trySend(Unit)
                    refreshOverlay()
                    updateUiStatus("ON • Analisis...")
                }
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

        val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({
            frameSignal.trySend(Unit)
        }, captureHandler)
        imageReader = reader

        virtualDisplay = projection.createVirtualDisplay(
            "ChessLensCaptureV2",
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
            var pendingStationaryConfirm = false

            while (isActive) {
                // Event-driven wakeup as soon as a new screen frame renders, with 80ms stationarity timeout!
                withTimeoutOrNull(80L) {
                    frameSignal.receive()
                }
                // Small coalescing pause (20ms) during active animations so we grab the latest settled frame
                delay(20L)

                // When user tapped the Minimalist Orb to OFF, pause scanning & arrows cleanly!
                if (!arrowsVisible) continue
                if (!autoMode && !manualSyncRequested) continue

                val isManual = manualSyncRequested
                if (isManual) {
                    manualSyncRequested = false
                    switchToCleanScan()
                    delay(85L)
                }

                val freshFrame = acquireNewFrameZeroBitmap()
                val hasFreshPixels = freshFrame != null
                val frame = freshFrame ?: lastCapturedFrame ?: continue

                // Skip redundant processing when screen is completely idle & nothing is waiting for confirmation!
                if (!hasFreshPixels && !isManual && !pendingStationaryConfirm && lockedBounds != null) {
                    if (monitorPhase == MonitorPhase.SHOWING_ARROWS &&
                        postArrowSnapshot == null &&
                        System.currentTimeMillis() >= arrowSnapshotDueAtMs
                    ) {
                        postArrowSnapshot = extract64SquareRgbSnapshot(frame, lockedBounds!!)
                    }
                    continue
                }

                tick++

                // ===== PHASE 2: SHOWING_ARROWS =====
                if (monitorPhase == MonitorPhase.SHOWING_ARROWS && !isManual) {
                    val bounds = lockedBounds
                    if (bounds == null) {
                        switchToCleanScan()
                        continue
                    }

                    if (!boxPinned && tick % 10 == 0 && !boardDetector.isStillValid(frame, bounds)) {
                        lockedBounds = null
                        stateTracker.reset()
                        applyForcedOrientation()
                        switchToCleanScan()
                        updateUiStatus("Cari papan...")
                        continue
                    }

                    val now = System.currentTimeMillis()
                    if (now < arrowSnapshotDueAtMs) continue

                    val currentSnap = extract64SquareRgbSnapshot(frame, bounds)
                    val refSnap = postArrowSnapshot
                    if (refSnap == null) {
                        postArrowSnapshot = currentSnap
                        continue
                    }

                    val changedSquares = countChangedSquares(refSnap, currentSnap, threshold = 18.0f)
                    if (changedSquares >= 2) {
                        analyzeJob?.cancel()
                        stockfish.interruptSearch()
                        switchToCleanScan()
                        pendingStationaryConfirm = true
                        delay(90L)
                    }
                    continue
                }

                // ===== PHASE 1: SCANNING_CLEAN =====
                val currentBounds = lockedBounds
                val needDetect = when {
                    currentBounds == null -> true
                    isManual && !boxPinned -> true
                    !boxPinned && tick % 10 == 0 -> !boardDetector.isStillValid(frame, currentBounds)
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
                    } else if (currentBounds != null && !boxPinned) {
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
                    delay(65L)
                    val confirmFrame = acquireNewFrameZeroBitmap() ?: frame
                    event = stateTracker.processFrame(confirmFrame, bounds, preferredSideOrNull())
                }

                when (event) {
                    is TrackerEvent.BoardChanging -> {
                        // Mark pendingStationaryConfirm = true so even if VirtualDisplay emits NO more frames
                        // (because the piece has stopped moving on a static/untimed screen!), the very next 80ms
                        // tick confirms stability using lastCapturedFrame!
                        pendingStationaryConfirm = true
                        analyzeJob?.cancel()
                        stockfish.interruptSearch()
                        clearArrowsOnly()
                    }
                    is TrackerEvent.GameStarted -> {
                        pendingStationaryConfirm = false
                        clearArrowsOnly()
                        evaluateTurnState(event.game, forcePlayerTurn = isManual)
                    }
                    is TrackerEvent.MoveDetected -> {
                        pendingStationaryConfirm = false
                        clearArrowsOnly()
                        evaluateTurnState(event.game, forcePlayerTurn = isManual)
                    }
                    is TrackerEvent.WaitingForStart -> {
                        pendingStationaryConfirm = false
                        updateUiStatus("Cari bidak...")
                        refreshOverlay()
                    }
                    is TrackerEvent.NoChange -> {
                        pendingStationaryConfirm = false
                        val g = stateTracker.game
                        if (isManual && g != null) {
                            evaluateTurnState(g, forcePlayerTurn = true)
                        } else if (g != null && isMyTurn(g) && latestSuggestions.isEmpty() && analyzeJob?.isActive != true) {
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
        val fen = game.toFen()
        val isTal = playStyleMode == PlayStyleMode.MIKHAIL_TAL

        // 1. Instant <0.5ms Gambit Opening Book Lookup (explicit Gambit first, then automatic Tal repertoire!)
        val explicitHit = GambitBook.lookupMove(activeGambitId, fen)
        val gambitHit = explicitHit ?: if (isTal) GambitBook.lookupTalRepertoireMove(fen) else null
        if (gambitHit != null) {
            val instantBookMove = MoveSuggestion(
                rank = 1,
                uciMove = gambitHit.uciMove,
                from = gambitHit.from,
                to = gambitHit.to,
                winPercent = 54,
                evalLabel = if (explicitHit == null && isTal) "TAL BOOK" else "GAMBIT",
                depth = 0,
                isGambitBook = true,
                gambitName = gambitHit.gambit.name,
                isTalMove = isTal
            )
            latestSuggestions = listOf(instantBookMove)
            val icon = if (isTal) "🔥" else "★"
            updateUiStatus("$icon ${gambitHit.uciMove} • ${gambitHit.gambit.name}")
            refreshOverlay()
        } else {
            updateUiStatus(if (isTal) "🔥 Analisis Tal..." else "Analisis...")
        }

        triggerHybridAnalysis(fen, gambitHit, isTal)
    }

    /**
     * Runs Stockfish 19 (with TalStyleEvaluator when Tal Mode is ON) and merges any active Gambit Book move
     * as #1 with Stockfish's top 2 alternatives as #2 and #3.
     */
    private fun triggerHybridAnalysis(fen: String, gambitHit: GambitBookHit?, isTal: Boolean) {
        analyzeJob?.cancel()
        stockfish.interruptSearch()
        analyzeJob = serviceScope.launch {
            val finalSfMoves = stockfish.analyze(fen, moveTimeMs, talMode = isTal) { progressMoves ->
                val currentGame = stateTracker.game
                if (!isMyTurn(currentGame)) {
                    switchToCleanScan()
                    return@analyze
                }
                val merged = mergeGambitWithStockfish(gambitHit, progressMoves, isTal)
                latestSuggestions = merged
                val top = merged.firstOrNull()
                if (top != null) {
                    updateUiStatus(formatTopMoveStatus(top))
                }
                refreshOverlay()
            }

            val currentGame = stateTracker.game
            if (isMyTurn(currentGame)) {
                val mergedFinal = mergeGambitWithStockfish(gambitHit, finalSfMoves, isTal)
                if (mergedFinal.isNotEmpty()) {
                    cachedFenForSuggestions = fen
                    cachedSuggestionsForFen = mergedFinal
                    showFinalSuggestions(mergedFinal)
                }
            }
        }
    }

    private fun mergeGambitWithStockfish(
        gambitHit: GambitBookHit?,
        sfMoves: List<MoveSuggestion>,
        isTal: Boolean
    ): List<MoveSuggestion> {
        if (gambitHit == null) return sfMoves
        val matchingSf = sfMoves.firstOrNull { it.uciMove == gambitHit.uciMove }
        val bookMove = MoveSuggestion(
            rank = 1,
            uciMove = gambitHit.uciMove,
            from = gambitHit.from,
            to = gambitHit.to,
            winPercent = matchingSf?.winPercent ?: 54,
            evalLabel = if (activeGambitId == GambitBook.NONE_ID && isTal) "TAL BOOK" else "GAMBIT",
            depth = matchingSf?.depth ?: 12,
            scoreCp = matchingSf?.scoreCp ?: 30,
            isGambitBook = true,
            gambitName = gambitHit.gambit.name,
            isTalMove = isTal
        )
        val alternatives = sfMoves
            .filter { it.uciMove != gambitHit.uciMove }
            .take(2)
            .mapIndexed { idx, m -> m.copy(rank = idx + 2, isTalMove = false) }
        return listOf(bookMove) + alternatives
    }

    private fun formatTopMoveStatus(top: MoveSuggestion): String = when {
        top.isGambitBook && top.isTalMove -> "🔥 ${top.uciMove} • ${top.winPercent}%"
        top.isGambitBook -> "★ ${top.uciMove} • ${top.winPercent}%"
        top.isTalMove -> "🔥 ${top.uciMove} • ${top.winPercent}%"
        else -> "${top.uciMove} • ${top.winPercent}%"
    }

    private fun showFinalSuggestions(moves: List<MoveSuggestion>) {
        latestSuggestions = moves
        postArrowSnapshot = null
        arrowSnapshotDueAtMs = System.currentTimeMillis() + 170L
        monitorPhase = MonitorPhase.SHOWING_ARROWS
        val top = moves.firstOrNull()
        if (top != null) {
            updateUiStatus(formatTopMoveStatus(top))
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
            for (i in va.indices) diffSum += abs(va[i] - vb[i])
            if ((diffSum / va.size) >= threshold) changed++
        }
        return changed
    }

    /**
     * Zero-Bitmap direct ByteBuffer RGBA frame extraction with double buffering.
     * Returns null when no new frame was produced by VirtualDisplay (meaning the screen is 100% static!).
     */
    private fun acquireNewFrameZeroBitmap(): RgbFrame? {
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "acquireLatestImage error", e)
            null
        } ?: return null

        return try {
            val w = image.width
            val h = image.height
            val plane = image.planes[0]
            val targetSize = w * h

            val buf = if (useBufA) {
                if (pixelBufA == null || pixelBufA!!.size != targetSize) pixelBufA = IntArray(targetSize)
                pixelBufA!!
            } else {
                if (pixelBufB == null || pixelBufB!!.size != targetSize) pixelBufB = IntArray(targetSize)
                pixelBufB!!
            }
            useBufA = !useBufA

            val rgb = RgbFrame.fromRgbaBuffer(
                buffer = plane.buffer,
                width = w,
                height = h,
                rowStride = plane.rowStride,
                pixelStride = plane.pixelStride,
                reuseBuffer = buf
            )
            lastCapturedFrame = rgb
            rgb
        } catch (e: Exception) {
            Log.e(TAG, "Failed extracting RGBA buffer", e)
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
        val arrowAlpha = if (minimalHudMode) {
            (hudOpacityPercent / 100f).coerceIn(0.28f, 1.0f)
        } else {
            1.0f
        }
        mainHandler.post {
            arrowOverlayView?.alpha = arrowAlpha
        }
        arrowOverlayView?.updateOverlay(
            bounds = scaledBounds,
            flipped = stateTracker.isFlipped,
            moves = latestSuggestions,
            visible = arrowsVisible,
            myTurn = isMyTurn(stateTracker.game),
            boxLocked = boxPinned
        )
    }

    private fun updateUiStatus(label: String) {
        lastStatusLabel = label
        val locked = lockedBounds != null
        val preview = stateTracker.renderVisualBoardPreview()
        floatingControlView?.updateState(
            label = label,
            boardLocked = locked,
            boxPositionPinned = boxPinned,
            autoMode = autoMode,
            visible = arrowsVisible,
            sideMode = playerSideMode,
            elo = targetElo,
            gambitId = activeGambitId,
            playStyle = playStyleMode,
            minimalHud = minimalHudMode,
            hudOpacity = hudOpacityPercent,
            engineName = stockfish.engineName,
            boardPreview = preview,
            suggestions = latestSuggestions
        )
        OverlayServiceState.update(
            OverlayStatus(
                running = true,
                boardLocked = locked,
                boxPinned = boxPinned,
                engineName = stockfish.engineName,
                summary = label,
                elo = targetElo,
                playerSide = playerSideMode,
                gambitId = activeGambitId,
                playStyle = playStyleMode,
                minimalHud = minimalHudMode,
                hudOpacity = hudOpacityPercent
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
        val styleTag = if (playStyleMode == PlayStyleMode.MIKHAIL_TAL) " • 🔥 Tal" else ""
        val gambitLabel = GambitBook.findById(activeGambitId)?.let { " • ${it.name}" } ?: ""
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ChessLens v2.2 (Elo $targetElo$styleTag$gambitLabel)")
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

        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        captureThread?.quitSafely()

        OverlayServiceState.update(
            OverlayStatus(
                running = false,
                summary = "Tidak aktif",
                elo = targetElo,
                playerSide = playerSideMode,
                gambitId = activeGambitId,
                playStyle = playStyleMode,
                minimalHud = minimalHudMode,
                hudOpacity = hudOpacityPercent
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
        const val EXTRA_GAMBIT_ID = "extra_gambit_id"
        const val EXTRA_PLAY_STYLE = "extra_play_style"
        const val EXTRA_MINIMAL_HUD = "extra_minimal_hud"
        const val EXTRA_HUD_OPACITY = "extra_hud_opacity"
    }
}
