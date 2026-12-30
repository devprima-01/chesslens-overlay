package com.chesslens.overlay

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.databinding.ActivityMainBinding
import com.chesslens.overlay.engine.EloProfile
import com.chesslens.overlay.gambit.GambitBook
import com.chesslens.overlay.gambit.GambitDefinition
import com.chesslens.overlay.service.OverlayMonitorService
import com.chesslens.overlay.service.OverlayServiceState
import com.chesslens.overlay.service.OverlaySettings
import com.chesslens.overlay.service.PlayStyleMode
import com.chesslens.overlay.service.PlayerSideMode
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var isServiceRunning = false
    private var suppressingUiSync = false
    private var selectedGambitId: String = GambitBook.NONE_ID

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionUi()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        requestMediaProjection()
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            savePreferences()
            val serviceIntent = Intent(this, OverlayMonitorService::class.java).apply {
                putExtra(OverlayMonitorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayMonitorService.EXTRA_RESULT_DATA, result.data)
                putExtra(OverlayMonitorService.EXTRA_AUTO_MODE, binding.switchAutoMode.isChecked)
                putExtra(OverlayMonitorService.EXTRA_MOVE_TIME_MS, selectedMoveTimeMs())
                putExtra(OverlayMonitorService.EXTRA_TARGET_ELO, selectedElo())
                putExtra(OverlayMonitorService.EXTRA_PLAYER_SIDE, selectedPlayerSide().name)
                putExtra(OverlayMonitorService.EXTRA_GAMBIT_ID, selectedGambitId)
                putExtra(OverlayMonitorService.EXTRA_PLAY_STYLE, selectedPlayStyle().name)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            val styleMsg = if (selectedPlayStyle() == PlayStyleMode.MIKHAIL_TAL) {
                "🔥 ChessLens v2.1 (Mode Mikhail Tal) aktif!"
            } else {
                "ChessLens v2.1 aktif! Buka papan catur di Chrome atau Brave."
            }
            Toast.makeText(this, styleMsg, Toast.LENGTH_LONG).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Izin tangkapan layar dibatalkan.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadPreferencesIntoUi()
        setupListeners()

        lifecycleScope.launch {
            OverlayServiceState.status.collect { status ->
                isServiceRunning = status.running
                val talBadge = if (status.playStyle == PlayStyleMode.MIKHAIL_TAL) " • 🔥 Tal" else ""
                binding.tvStatus.text = if (status.running) {
                    "Aktif • ${status.summary} (Elo ${status.elo}$talBadge)"
                } else {
                    "Siap dijalankan (${status.engineName}$talBadge)"
                }
                binding.btnToggleOverlay.text = if (status.running) {
                    "Hentikan Floating Overlay"
                } else {
                    "Mulai Floating Overlay"
                }
                val tintRes = if (status.running) R.color.accent_red else R.color.accent_green
                binding.btnToggleOverlay.setBackgroundTintList(
                    ContextCompat.getColorStateList(this@MainActivity, tintRes)
                )

                if (status.running) {
                    suppressingUiSync = true
                    val snappedElo = ((status.elo / 50) * 50).coerceIn(100, 3300).toFloat()
                    if (binding.sliderElo.value != snappedElo) {
                        binding.sliderElo.value = snappedElo
                    }
                    updateEloLabel(status.elo)

                    val targetRb = when (status.playerSide) {
                        PlayerSideMode.WHITE -> R.id.rbSideWhite
                        PlayerSideMode.BLACK -> R.id.rbSideBlack
                        PlayerSideMode.AUTO -> R.id.rbSideAuto
                    }
                    if (binding.rgPlayerSide.checkedRadioButtonId != targetRb) {
                        binding.rgPlayerSide.check(targetRb)
                    }

                    val targetStyleRb = if (status.playStyle == PlayStyleMode.MIKHAIL_TAL) {
                        R.id.rbStyleTal
                    } else {
                        R.id.rbStyleNormal
                    }
                    if (binding.rgPlayStyle.checkedRadioButtonId != targetStyleRb) {
                        binding.rgPlayStyle.check(targetStyleRb)
                    }
                    updatePlayStyleCardUi()

                    if (selectedGambitId != status.gambitId) {
                        selectedGambitId = status.gambitId
                    }
                    updateGambitCardUi()
                    suppressingUiSync = false
                }
            }
        }
    }

    private fun setupListeners() {
        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
        }

        binding.btnToggleOverlay.setOnClickListener {
            if (isServiceRunning) {
                stopService(Intent(this, OverlayMonitorService::class.java))
            } else {
                startOverlayFlow()
            }
        }

        binding.rgPlayStyle.setOnCheckedChangeListener { _, _ ->
            updatePlayStyleCardUi()
            updateGambitCardUi()
            if (!suppressingUiSync) {
                savePreferences()
                pushLiveSettingsIfRunning()
            }
        }

        binding.btnQuickAlienGambit.setOnClickListener {
            suppressingUiSync = true
            binding.rgPlayStyle.check(R.id.rbStyleTal)
            selectedGambitId = "alien_gambit"
            binding.rgPlayerSide.check(R.id.rbSideWhite)
            suppressingUiSync = false

            updatePlayStyleCardUi()
            updateGambitCardUi()
            savePreferences()
            pushLiveSettingsIfRunning()
            Toast.makeText(
                this,
                "👽🔥 Alien Gambit (6.Nxf7!!) + Mode Mikhail Tal aktif!",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnPickGambit.setOnClickListener {
            showSearchableGambitPickerDialog()
        }

        binding.btnClearGambit.setOnClickListener {
            selectedGambitId = GambitBook.NONE_ID
            updateGambitCardUi()
            savePreferences()
            pushLiveSettingsIfRunning()
        }

        binding.sliderElo.addOnChangeListener { _, value, fromUser ->
            val elo = EloProfile.clamp(value.toInt())
            updateEloLabel(elo)
            if (fromUser && !suppressingUiSync) {
                savePreferences()
                pushLiveSettingsIfRunning()
            }
        }

        binding.btnElo200.setOnClickListener { setEloPreset(200) }
        binding.btnElo800.setOnClickListener { setEloPreset(800) }
        binding.btnElo1400.setOnClickListener { setEloPreset(1400) }
        binding.btnElo2200.setOnClickListener { setEloPreset(2200) }
        binding.btnEloMax.setOnClickListener { setEloPreset(3300) }

        binding.rgPlayerSide.setOnCheckedChangeListener { _, _ ->
            if (!suppressingUiSync) {
                savePreferences()
                pushLiveSettingsIfRunning()
            }
        }

        binding.switchAutoMode.setOnCheckedChangeListener { _, _ ->
            if (!suppressingUiSync) {
                savePreferences()
                pushLiveSettingsIfRunning()
            }
        }

        binding.rgSpeed.setOnCheckedChangeListener { _, _ ->
            if (!suppressingUiSync) {
                savePreferences()
                pushLiveSettingsIfRunning()
            }
        }
    }

    /**
     * Interactive dark-mode dialog with live search + All(56)/White(28)/Black(28) filter tabs.
     */
    private fun showSearchableGambitPickerDialog() {
        var colorFilter: PieceColor? = null
        var query = ""

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            setBackgroundColor(Color.rgb(16, 22, 33))
        }

        val totalCount = GambitBook.allGambits.size
        val whiteCount = GambitBook.forColor(PieceColor.WHITE).size
        val blackCount = GambitBook.forColor(PieceColor.BLACK).size

        val title = TextView(this).apply {
            text = "Pilih Pembukaan Gambit ($totalCount Variasi)"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        root.addView(title)

        val searchInput = EditText(this).apply {
            hint = "Cari gambit (misal: Alien, Tal, Stafford, Morra, Evans)..."
            setHintTextColor(Color.rgb(120, 135, 155))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setSingleLine(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.rgb(26, 35, 50))
                setStroke(dp(1), Color.rgb(45, 60, 85))
            }
        }
        root.addView(searchInput)

        // Filter tabs row: Semua (56) | Putih (28) | Hitam (28)
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(8)
            }
        }

        val tabAll = makeFilterTab("Semua ($totalCount)", active = true)
        val tabWhite = makeFilterTab("Putih ($whiteCount)", active = false)
        val tabBlack = makeFilterTab("Hitam ($blackCount)", active = false)
        tabRow.addView(tabAll)
        tabRow.addView(tabWhite)
        tabRow.addView(tabBlack)
        root.addView(tabRow)

        var filteredList: List<GambitDefinition> = GambitBook.allGambits

        val listView = ListView(this).apply {
            dividerHeight = dp(6)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(390)
            )
        }
        root.addView(listView)

        lateinit var dialog: AlertDialog

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredList.size
            override fun getItem(position: Int): GambitDefinition = filteredList[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val item = getItem(position)
                val isSelected = item.id == selectedGambitId

                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(if (isSelected) Color.rgb(22, 48, 42) else Color.rgb(24, 32, 46))
                        setStroke(
                            dp(1),
                            if (isSelected) Color.rgb(0, 232, 126) else Color.rgb(42, 54, 74)
                        )
                    }
                }

                val topLine = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }

                val badge = TextView(this@MainActivity).apply {
                    val isW = item.color == PieceColor.WHITE
                    text = if (isW) "PUTIH" else "HITAM"
                    setTextColor(if (isW) Color.rgb(12, 18, 28) else Color.rgb(255, 200, 100))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setPadding(dp(7), dp(2), dp(7), dp(2))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(6).toFloat()
                        setColor(if (isW) Color.rgb(240, 246, 252) else Color.rgb(48, 36, 20))
                        setStroke(dp(1), if (isW) Color.WHITE else Color.rgb(255, 183, 77))
                    }
                }
                topLine.addView(badge)

                val nameTv = TextView(this@MainActivity).apply {
                    text = if (isSelected) "  ★ ${item.name}" else "  ${item.name}"
                    setTextColor(if (isSelected) Color.rgb(0, 232, 126) else Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                topLine.addView(nameTv)
                card.addView(topLine)

                val sigTv = TextView(this@MainActivity).apply {
                    text = item.signature
                    setTextColor(Color.rgb(41, 182, 246))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setPadding(0, dp(3), 0, dp(2))
                }
                card.addView(sigTv)

                val descTv = TextView(this@MainActivity).apply {
                    text = item.description
                    setTextColor(Color.rgb(165, 180, 200))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                }
                card.addView(descTv)

                card.setOnClickListener {
                    selectGambitAndAlignSide(item)
                    dialog.dismiss()
                }
                return card
            }
        }
        listView.adapter = adapter

        fun refreshFilter() {
            val q = query.trim().lowercase()
            filteredList = GambitBook.forColor(colorFilter).filter { g ->
                q.isEmpty() ||
                    g.name.lowercase().contains(q) ||
                    g.signature.lowercase().contains(q) ||
                    g.description.lowercase().contains(q)
            }
            styleFilterTab(tabAll, colorFilter == null)
            styleFilterTab(tabWhite, colorFilter == PieceColor.WHITE)
            styleFilterTab(tabBlack, colorFilter == PieceColor.BLACK)
            adapter.notifyDataSetChanged()
        }

        tabAll.setOnClickListener { colorFilter = null; refreshFilter() }
        tabWhite.setOnClickListener { colorFilter = PieceColor.WHITE; refreshFilter() }
        tabBlack.setOnClickListener { colorFilter = PieceColor.BLACK; refreshFilter() }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString() ?: ""
                refreshFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        dialog = AlertDialog.Builder(this)
            .setView(root)
            .setNegativeButton("Tutup", null)
            .setNeutralButton("Gambit OFF (Auto)") { _, _ ->
                selectedGambitId = GambitBook.NONE_ID
                updateGambitCardUi()
                savePreferences()
                pushLiveSettingsIfRunning()
            }
            .create()

        dialog.show()
    }

    private fun selectGambitAndAlignSide(gambit: GambitDefinition) {
        suppressingUiSync = true
        selectedGambitId = gambit.id
        val targetSideRb = if (gambit.color == PieceColor.WHITE) R.id.rbSideWhite else R.id.rbSideBlack
        binding.rgPlayerSide.check(targetSideRb)
        suppressingUiSync = false

        updateGambitCardUi()
        savePreferences()
        pushLiveSettingsIfRunning()

        val colorLabel = if (gambit.color == PieceColor.WHITE) "Putih" else "Hitam"
        Toast.makeText(this, "★ ${gambit.name} aktif ($colorLabel)", Toast.LENGTH_SHORT).show()
    }

    private fun updatePlayStyleCardUi() {
        val isTal = selectedPlayStyle() == PlayStyleMode.MIKHAIL_TAL
        val strokeColor = ContextCompat.getColor(
            this,
            if (isTal) R.color.accent_tal else R.color.card_stroke
        )
        binding.cardPlayStyle.strokeColor = strokeColor
        binding.tvPlayStyleDesc.text = if (isTal) {
            "🔥 MODE MIKHAIL TAL AKTIF: Pembukaan otomatis diarahkan ke gambit tajam Tal (Alien, Smith-Morra, Evans, Traxler, Benoni), lalu di middlegame engine mencari pengorbanan bidak & serangan Raja lawan (#1 ★ TAL) sambil tetap menampilkan langkah objektif aman di #2!"
        } else {
            "Mode Objektif Stockfish 19 NNUE: Mengutamakan akurasi tertinggi & langkah paling solid. Aktifkan 🔥 Mode Mikhail Tal di atas jika ingin bermain agresif penuh pengorbanan!"
        }
    }

    private fun updateGambitCardUi() {
        val g = GambitBook.findById(selectedGambitId)
        val isTal = selectedPlayStyle() == PlayStyleMode.MIKHAIL_TAL
        if (g != null) {
            val sideTag = if (g.color == PieceColor.WHITE) "PUTIH" else "HITAM"
            binding.tvSelectedGambitName.text = "★ ${g.name} [$sideTag]"
            binding.tvSelectedGambitName.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
            binding.tvSelectedGambitMoves.text = g.signature
            binding.tvSelectedGambitDesc.text = g.description
        } else if (isTal) {
            binding.tvSelectedGambitName.text = "🔥 Repertoar Otomatis Mikhail Tal"
            binding.tvSelectedGambitName.setTextColor(ContextCompat.getColor(this, R.color.accent_tal))
            binding.tvSelectedGambitMoves.text = "Alien • Smith-Morra • Evans • Traxler • Stafford • Benoni"
            binding.tvSelectedGambitDesc.text =
                "Karena Mode Mikhail Tal aktif & tidak ada 1 gambit tunggal yang dikunci, pembukaan otomatis memilih gambit favorit Tal sesuai pertahanan lawan! Anda tetap bisa mengunci 1 dari 56 gambit di bawah."
        } else {
            binding.tvSelectedGambitName.text = "Stockfish Murni (Tanpa Gambit)"
            binding.tvSelectedGambitName.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            binding.tvSelectedGambitMoves.text = "Mode kalkulasi objektif Stockfish 19 NNUE"
            binding.tvSelectedGambitDesc.text =
                "Pilih salah satu dari 56 pembukaan gambit (28 Putih + 28 Hitam, termasuk Alien Gambit!). Jika lawan menyimpang atau pembukaan selesai, otomatis lanjut ke Stockfish!"
        }
    }

    private fun makeFilterTab(label: String, active: Boolean): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(5)
            }
            styleFilterTab(this, active)
        }
    }

    private fun styleFilterTab(tab: TextView, active: Boolean) {
        tab.setTextColor(if (active) Color.rgb(12, 16, 24) else Color.rgb(210, 220, 235))
        tab.background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(if (active) Color.rgb(0, 232, 126) else Color.rgb(30, 40, 56))
        }
    }

    private fun setEloPreset(elo: Int) {
        binding.sliderElo.value = EloProfile.clamp(elo).toFloat()
        updateEloLabel(elo)
        savePreferences()
        pushLiveSettingsIfRunning()
    }

    private fun loadPreferencesIntoUi() {
        suppressingUiSync = true
        binding.switchAutoMode.isChecked = OverlaySettings.isAutoMode(this)
        binding.switchMinimalHud.isChecked = OverlaySettings.isMinimalHud(this)

        val savedOpacity = OverlaySettings.getHudOpacity(this)
        val snappedOpacity = ((savedOpacity / 5) * 5).coerceIn(15, 100).toFloat()
        binding.sliderOpacity.value = snappedOpacity
        updateOpacityLabel(savedOpacity)

        val savedElo = OverlaySettings.getTargetElo(this)
        val snappedElo = ((savedElo / 50) * 50).coerceIn(100, 3300).toFloat()
        binding.sliderElo.value = snappedElo
        updateEloLabel(savedElo)

        val sideId = when (OverlaySettings.getPlayerSide(this)) {
            PlayerSideMode.WHITE -> R.id.rbSideWhite
            PlayerSideMode.BLACK -> R.id.rbSideBlack
            PlayerSideMode.AUTO -> R.id.rbSideAuto
        }
        binding.rgPlayerSide.check(sideId)

        val styleId = when (OverlaySettings.getPlayStyle(this)) {
            PlayStyleMode.MIKHAIL_TAL -> R.id.rbStyleTal
            PlayStyleMode.NORMAL -> R.id.rbStyleNormal
        }
        binding.rgPlayStyle.check(styleId)

        val speedId = when (OverlaySettings.getMoveTimeMs(this)) {
            in 1..220 -> R.id.rbFast
            in 600..5000 -> R.id.rbDeep
            else -> R.id.rbBalanced
        }
        binding.rgSpeed.check(speedId)

        selectedGambitId = OverlaySettings.getGambitId(this)
        updatePlayStyleCardUi()
        updateGambitCardUi()
        suppressingUiSync = false
    }

    private fun savePreferences() {
        OverlaySettings.setAutoMode(this, binding.switchAutoMode.isChecked)
        OverlaySettings.setMoveTimeMs(this, selectedMoveTimeMs())
        OverlaySettings.setTargetElo(this, selectedElo())
        OverlaySettings.setPlayerSide(this, selectedPlayerSide())
        OverlaySettings.setGambitId(this, selectedGambitId)
        OverlaySettings.setPlayStyle(this, selectedPlayStyle())
        OverlaySettings.setMinimalHud(this, binding.switchMinimalHud.isChecked)
        OverlaySettings.setHudOpacity(this, selectedOpacity())
    }

    private fun pushLiveSettingsIfRunning() {
        if (!isServiceRunning) return
        val intent = Intent(this, OverlayMonitorService::class.java).apply {
            action = OverlayMonitorService.ACTION_UPDATE_SETTINGS
            putExtra(OverlayMonitorService.EXTRA_AUTO_MODE, binding.switchAutoMode.isChecked)
            putExtra(OverlayMonitorService.EXTRA_MOVE_TIME_MS, selectedMoveTimeMs())
            putExtra(OverlayMonitorService.EXTRA_TARGET_ELO, selectedElo())
            putExtra(OverlayMonitorService.EXTRA_PLAYER_SIDE, selectedPlayerSide().name)
            putExtra(OverlayMonitorService.EXTRA_GAMBIT_ID, selectedGambitId)
            putExtra(OverlayMonitorService.EXTRA_PLAY_STYLE, selectedPlayStyle().name)
            putExtra(OverlayMonitorService.EXTRA_MINIMAL_HUD, binding.switchMinimalHud.isChecked)
            putExtra(OverlayMonitorService.EXTRA_HUD_OPACITY, selectedOpacity())
        }
        startService(intent)
    }

    private fun updateEloLabel(elo: Int) {
        val clamped = EloProfile.clamp(elo)
        binding.tvEloBadge.text = "$clamped • ${EloProfile.tierLabel(clamped)}"
    }

    private fun updateOpacityLabel(pct: Int) {
        val clamped = pct.coerceIn(15, 100)
        val desc = when {
            clamped <= 25 -> "Sangat Samar"
            clamped <= 45 -> "Samar"
            clamped <= 75 -> "Sedang"
            else -> "Jelas"
        }
        binding.tvOpacityBadge.text = "$clamped% • $desc"
    }

    private fun selectedOpacity(): Int = binding.sliderOpacity.value.toInt().coerceIn(15, 100)

    override fun onResume() {
        super.onResume()
        updatePermissionUi()
    }

    private fun updatePermissionUi() {
        val hasOverlay = Settings.canDrawOverlays(this)
        binding.tvPermissionInfo.text = if (hasOverlay) {
            "Izin Tampil di Atas Aplikasi: Aktif ✓"
        } else {
            "Izin Tampil di Atas Aplikasi: Belum diaktifkan"
        }
        binding.btnGrantOverlay.visibility = if (hasOverlay) View.GONE else View.VISIBLE
    }

    private fun startOverlayFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Aktifkan izin Tampil di Atas Aplikasi terlebih dahulu.", Toast.LENGTH_SHORT).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        requestMediaProjection()
    }

    private fun requestMediaProjection() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun selectedElo(): Int = EloProfile.clamp(binding.sliderElo.value.toInt())

    private fun selectedPlayerSide(): PlayerSideMode = when (binding.rgPlayerSide.checkedRadioButtonId) {
        R.id.rbSideWhite -> PlayerSideMode.WHITE
        R.id.rbSideBlack -> PlayerSideMode.BLACK
        else -> PlayerSideMode.AUTO
    }

    private fun selectedPlayStyle(): PlayStyleMode = when (binding.rgPlayStyle.checkedRadioButtonId) {
        R.id.rbStyleTal -> PlayStyleMode.MIKHAIL_TAL
        else -> PlayStyleMode.NORMAL
    }

    private fun selectedMoveTimeMs(): Int = when (binding.rgSpeed.checkedRadioButtonId) {
        R.id.rbFast -> 180
        R.id.rbDeep -> 800
        else -> 350
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
