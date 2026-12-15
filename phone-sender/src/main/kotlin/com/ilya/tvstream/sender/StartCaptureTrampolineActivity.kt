package com.ilya.tvstream.sender

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.SenderForegroundService

/**
 * Visible trampoline Activity required by Android background foreground-service restrictions
 * when starting or toggling capture from the Quick Settings Tile, 1x1 Home Widget, or Pinned TV Shortcut.
 */
class StartCaptureTrampolineActivity : ComponentActivity() {

    private var pendingTargetHost: String? = null
    private var pendingTargetPort: Int = 47820
    private var pendingTargetBtAddr: String? = null
    private var pendingTargetName: String? = null

    private val consentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val svc = Intent(this, SenderForegroundService::class.java).apply {
                action = SenderForegroundService.ACTION_START_MEDIA_PROJECTION
                putExtra(SenderForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(SenderForegroundService.EXTRA_RESULT_DATA, data)
                attachPendingTargetExtras(this)
            }
            ContextCompat.startForegroundService(this, svc)
        }
        finishAndRemoveTask()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        pendingTargetHost = intent?.getStringExtra(EXTRA_TARGET_HOST)
        pendingTargetPort = intent?.getIntExtra(EXTRA_TARGET_PORT, 47820) ?: 47820
        pendingTargetBtAddr = intent?.getStringExtra(EXTRA_TARGET_BT_ADDR)
        pendingTargetName = intent?.getStringExtra(EXTRA_TARGET_NAME)

        val explicitlyStop = intent?.getBooleanExtra(EXTRA_STOP_IF_ACTIVE, false) == true
        val toggleIfActive = intent?.getBooleanExtra(EXTRA_TOGGLE_IF_ACTIVE, false) == true
        val isStreamingNow = SenderForegroundService.isStreamingGlobal
        val hasTargetOverride = !pendingTargetHost.isNullOrBlank() ||
            !pendingTargetBtAddr.isNullOrBlank() ||
            !pendingTargetName.isNullOrBlank()
        val sameTargetRequested = if (!hasTargetOverride) {
            true
        } else {
            val activeName = SenderForegroundService.activeReceiverNameGlobal
            val activeHost = SenderForegroundService.activeReceiverHostGlobal
            val activeBt = SenderForegroundService.activeReceiverBtAddrGlobal
            (!activeHost.isNullOrBlank() && !pendingTargetHost.isNullOrBlank() &&
                activeHost.equals(pendingTargetHost, ignoreCase = true)) ||
                (!activeBt.isNullOrBlank() && !pendingTargetBtAddr.isNullOrBlank() &&
                    activeBt.equals(pendingTargetBtAddr, ignoreCase = true)) ||
                (!activeName.isNullOrBlank() && !pendingTargetName.isNullOrBlank() &&
                    activeName.equals(pendingTargetName, ignoreCase = true))
        }

        if (explicitlyStop || (toggleIfActive && isStreamingNow && sameTargetRequested)) {
            startService(
                Intent(this, SenderForegroundService::class.java)
                    .setAction(SenderForegroundService.ACTION_RETURN_TO_PHONE)
            )
            finishAndRemoveTask()
            return
        }

        val prefs = getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE)
        val useShizuku = prefs.getString("capture_mode", CaptureModePreference.MEDIA_PROJECTION.name) ==
            CaptureModePreference.SHIZUKU_SILENT.name

        if (useShizuku) {
            val svc = Intent(this, SenderForegroundService::class.java).apply {
                action = SenderForegroundService.ACTION_START_SHIZUKU
                attachPendingTargetExtras(this)
            }
            ContextCompat.startForegroundService(this, svc)
            finishAndRemoveTask()
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, getString(R.string.phone_toast_record_audio_required), Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        consentLauncher.launch(captureIntent)
    }

    private fun attachPendingTargetExtras(targetIntent: Intent) {
        pendingTargetHost?.let { targetIntent.putExtra(EXTRA_TARGET_HOST, it) }
        if (pendingTargetPort in 1..65535) {
            targetIntent.putExtra(EXTRA_TARGET_PORT, pendingTargetPort)
        }
        pendingTargetBtAddr?.let { targetIntent.putExtra(EXTRA_TARGET_BT_ADDR, it) }
        pendingTargetName?.let { targetIntent.putExtra(EXTRA_TARGET_NAME, it) }
    }

    companion object {
        const val ACTION_WIDGET_TOGGLE = "com.ilya.tvstream.sender.action.WIDGET_TOGGLE"
        const val ACTION_PINNED_TV_SHORTCUT = "com.ilya.tvstream.sender.action.PINNED_TV_SHORTCUT"
        const val EXTRA_STOP_IF_ACTIVE = "stop_if_active"
        const val EXTRA_TOGGLE_IF_ACTIVE = "toggle_if_active"
        const val EXTRA_TARGET_HOST = "target_host"
        const val EXTRA_TARGET_PORT = "target_port"
        const val EXTRA_TARGET_BT_ADDR = "target_bt_addr"
        const val EXTRA_TARGET_NAME = "target_name"
    }
}
