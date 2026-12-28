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
import com.chesslens.overlay.service.OverlayMonitorService
import com.chesslens.overlay.service.OverlayServiceState
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var isServiceRunning = false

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
            val serviceIntent = Intent(this, OverlayMonitorService::class.java).apply {
                putExtra(OverlayMonitorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayMonitorService.EXTRA_RESULT_DATA, result.data)
                putExtra(OverlayMonitorService.EXTRA_AUTO_MODE, binding.switchAutoMode.isChecked)
                putExtra(OverlayMonitorService.EXTRA_MOVE_TIME_MS, selectedMoveTimeMs())
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(
                this,
                "Overlay aktif! Sekarang buka papan catur di Chrome atau Brave.",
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

        lifecycleScope.launch {
            OverlayServiceState.status.collect { status ->
                isServiceRunning = status.running
                binding.tvStatus.text = if (status.running) {
                    "Aktif • ${status.summary}"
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
            }
        }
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

    private fun selectedMoveTimeMs(): Int = when (binding.rgSpeed.checkedRadioButtonId) {
        R.id.rbFast -> 400
        R.id.rbDeep -> 1400
        else -> 700
    }
}
