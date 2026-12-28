package com.chesslens.overlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.chesslens.overlay.databinding.ActivityMainBinding
import com.chesslens.overlay.engine.EloProfile
import com.chesslens.overlay.service.OverlayMonitorService
import com.chesslens.overlay.service.OverlayServiceState
import com.chesslens.overlay.service.OverlaySettings
import com.chesslens.overlay.service.PlayerSideMode
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var isServiceRunning = false
    private var suppressingUiSync = false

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
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(
                this,
                "Overlay aktif! Buka papan catur di Chrome atau Brave.",
                Toast.LENGTH_LONG
            ).show()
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
                binding.tvStatus.text = if (status.running) {
                    "Aktif • ${status.summary} (Elo ${status.elo})"
                } else {
                    "Siap dijalankan (${status.engineName})"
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

                // Sync live changes made from the floating panel back to MainActivity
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

    private fun setEloPreset(elo: Int) {
        binding.sliderElo.value = EloProfile.clamp(elo).toFloat()
        updateEloLabel(elo)
        savePreferences()
        pushLiveSettingsIfRunning()
    }

    private fun loadPreferencesIntoUi() {
        suppressingUiSync = true
        binding.switchAutoMode.isChecked = OverlaySettings.isAutoMode(this)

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

        val speedId = when (OverlaySettings.getMoveTimeMs(this)) {
            300 -> R.id.rbFast
            1200 -> R.id.rbDeep
            else -> R.id.rbBalanced
        }
        binding.rgSpeed.check(speedId)
        suppressingUiSync = false
    }

    private fun savePreferences() {
        OverlaySettings.setAutoMode(this, binding.switchAutoMode.isChecked)
        OverlaySettings.setMoveTimeMs(this, selectedMoveTimeMs())
        OverlaySettings.setTargetElo(this, selectedElo())
        OverlaySettings.setPlayerSide(this, selectedPlayerSide())
    }

    private fun pushLiveSettingsIfRunning() {
        if (!isServiceRunning) return
        val intent = Intent(this, OverlayMonitorService::class.java).apply {
            action = OverlayMonitorService.ACTION_UPDATE_SETTINGS
            putExtra(OverlayMonitorService.EXTRA_AUTO_MODE, binding.switchAutoMode.isChecked)
            putExtra(OverlayMonitorService.EXTRA_MOVE_TIME_MS, selectedMoveTimeMs())
            putExtra(OverlayMonitorService.EXTRA_TARGET_ELO, selectedElo())
            putExtra(OverlayMonitorService.EXTRA_PLAYER_SIDE, selectedPlayerSide().name)
        }
        startService(intent)
    }

    private fun updateEloLabel(elo: Int) {
        val clamped = EloProfile.clamp(elo)
        binding.tvEloBadge.text = "$clamped • ${EloProfile.tierLabel(clamped)}"
    }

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

    private fun selectedMoveTimeMs(): Int = when (binding.rgSpeed.checkedRadioButtonId) {
        R.id.rbFast -> 300
        R.id.rbDeep -> 1200
        else -> 500
    }
}
