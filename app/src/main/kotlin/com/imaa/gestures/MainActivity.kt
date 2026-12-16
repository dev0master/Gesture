package com.imaa.gestures

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.google.android.material.slider.Slider
import com.imaa.gestures.service.GestureForegroundService
import com.imaa.gestures.ui.PermissionsHelper
<<<<<<< HEAD
import com.imaa.gestures.ui.SettingsActivity
=======
import com.imaa.gestures.ui.PointerSettings
import java.util.Locale
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var permissionButton: Button
    private lateinit var accessibilityButton: Button
    private lateinit var overlayButton: Button
    private lateinit var startStopButton: Button
<<<<<<< HEAD
    private lateinit var settingsButton: Button
=======
    private lateinit var speedLabel: TextView
    private lateinit var speedSlider: Slider
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshUi() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        permissionButton = findViewById(R.id.permissionButton)
        accessibilityButton = findViewById(R.id.accessibilityButton)
        overlayButton = findViewById(R.id.overlayButton)
        startStopButton = findViewById(R.id.startStopButton)
        settingsButton = findViewById(R.id.settingsButton)

        permissionButton.setOnClickListener { requestRuntimePermissions() }
        accessibilityButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        overlayButton.setOnClickListener { openOverlaySettings() }
        startStopButton.setOnClickListener { toggleService() }
<<<<<<< HEAD
        settingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
=======

        speedLabel = findViewById(R.id.speedLabel)
        speedSlider = findViewById(R.id.speedSlider)
        // Snap the stored value to the slider's 0.1 steps (Slider rejects off-step values).
        val stored = PointerSettings.speed(this)
        speedSlider.value = (Math.round(stored * 10f) / 10f)
            .coerceIn(PointerSettings.SPEED_MIN, PointerSettings.SPEED_MAX)
        speedSlider.setLabelFormatter { formatSpeed(it) + "×" }
        showSpeed(speedSlider.value)
        // The running service listens for this preference and applies it live.
        speedSlider.addOnChangeListener { _, value, fromUser ->
            showSpeed(value)
            if (fromUser) PointerSettings.setSpeed(this, value)
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (!PermissionsHelper.hasCamera(this)) {
            needed += Manifest.permission.CAMERA
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PermissionsHelper.hasNotifications(this)
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            refreshUi()
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "package:$packageName".toUri()
        )
        startActivity(intent)
    }

    private fun toggleService() {
        val intent = Intent(this, GestureForegroundService::class.java)
        if (GestureForegroundService.isRunning) {
            intent.action = GestureForegroundService.ACTION_STOP
            startService(intent)
        } else {
            ContextCompat.startForegroundService(this, intent)
        }
        startStopButton.postDelayed({ refreshUi() }, 300)
    }

    private fun refreshUi() {
        val cameraOk = PermissionsHelper.hasCamera(this)
        val notificationsOk = PermissionsHelper.hasNotifications(this)
        val accessibilityOk = PermissionsHelper.isAccessibilityEnabled(this)
        val overlayOk = PermissionsHelper.hasOverlay(this)
        val running = GestureForegroundService.isRunning

        permissionButton.visibility =
            if (cameraOk && notificationsOk) View.GONE else View.VISIBLE
        accessibilityButton.visibility =
            if (accessibilityOk) View.GONE else View.VISIBLE
        overlayButton.visibility =
            if (overlayOk) View.GONE else View.VISIBLE

        startStopButton.isEnabled =
            cameraOk && notificationsOk && accessibilityOk && overlayOk
        startStopButton.text = getString(
            if (running) R.string.stop_service else R.string.start_service
        )

        statusText.text = buildString {
            appendLine(getString(R.string.permission_camera, mark(cameraOk)))
            appendLine(getString(R.string.permission_notifications, mark(notificationsOk)))
            appendLine(getString(R.string.permission_accessibility, mark(accessibilityOk)))
            appendLine(getString(R.string.permission_overlay, mark(overlayOk)))
            append(getString(if (running) R.string.status_running else R.string.status_stopped))
        }
    }

    private fun showSpeed(value: Float) {
        speedLabel.text = getString(R.string.pointer_speed, formatSpeed(value))
    }

    private fun formatSpeed(value: Float): String = String.format(Locale.US, "%.1f", value)

    private fun mark(ok: Boolean): String = if (ok) "✓" else "✗"
}
