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
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.SenderForegroundService

/**
 * Visible trampoline Activity required by Android background foreground-service restrictions
 * when starting or toggling capture from the Quick Settings Tile or Home Launcher Shortcut.
 */
class StartCaptureTrampolineActivity : ComponentActivity() {

    private val consentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val svc = Intent(this, SenderForegroundService::class.java).apply {
                action = SenderForegroundService.ACTION_START_MEDIA_PROJECTION
                putExtra(SenderForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(SenderForegroundService.EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(this, svc)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent?.getBooleanExtra(EXTRA_STOP_IF_ACTIVE, false) == true) {
            startService(Intent(this, SenderForegroundService::class.java).setAction(SenderForegroundService.ACTION_RETURN_TO_PHONE))
            finish()
            return
        }

        val prefs = getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE)
        val useShizuku = prefs.getString("capture_mode", CaptureModePreference.MEDIA_PROJECTION.name) ==
            CaptureModePreference.SHIZUKU_SILENT.name

        if (useShizuku) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, SenderForegroundService::class.java).setAction(SenderForegroundService.ACTION_START_SHIZUKU)
            )
            finish()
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

    companion object {
        const val EXTRA_STOP_IF_ACTIVE = "stop_if_active"
    }
}
