package com.example.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import com.example.VayuApplication
import com.example.service.AgentForegroundService

/**
 * Collects the one-time MediaProjection consent result ONLY and immediately forwards it
 * to AgentForegroundService (ACTION_START_PROJECTION). The service calls startForeground()
 * with FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION first before calling getMediaProjection().
 */
class MediaProjectionRequestActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(mgr.createScreenCaptureIntent(), REQ_CAPTURE)
        }.onFailure {
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                val svcIntent = Intent(this, AgentForegroundService::class.java).apply {
                    action = AgentForegroundService.ACTION_START_PROJECTION
                    putExtra(AgentForegroundService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(AgentForegroundService.EXTRA_RESULT_DATA, data)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svcIntent)
                } else {
                    startService(svcIntent)
                }
            } else {
                (application as? VayuApplication)?.stateHolder?.update {
                    it.copy(mediaProjectionReady = false, statusMessage = "Screen capture permission cancelled")
                }
            }
        }
        finish()
    }

    companion object {
        private const val REQ_CAPTURE = 9104
    }
}
