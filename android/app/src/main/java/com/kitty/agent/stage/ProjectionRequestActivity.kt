package com.kitty.agent.stage

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.getSystemService
import com.kitty.agent.core.virtualdisplay.ProjectionTokenStore
import com.kitty.agent.service.KittyProjectionForegroundService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Hosts the system MediaProjection consent dialog. Headless services cannot show this
 * dialog themselves, so the agent service starts this activity, which captures the
 * user's choice and stores the token for the session.
 */
@AndroidEntryPoint
class ProjectionRequestActivity : ComponentActivity() {
    @Inject lateinit var projectionTokenStore: ProjectionTokenStore

    private val launcher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            Log.i(TAG, "User approved projection; storing token + starting projection FGS.")
            projectionTokenStore.store(result.resultCode, data)
            KittyProjectionForegroundService.start(this)
        } else {
            Log.w(TAG, "User declined or cancelled projection consent (resultCode=${result.resultCode}).")
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pm = getSystemService<MediaProjectionManager>()
        if (pm == null) {
            Log.e(TAG, "MediaProjectionManager unavailable on this device.")
            finish()
            return
        }
        Log.d(TAG, "Launching MediaProjection consent dialog.")
        launcher.launch(pm.createScreenCaptureIntent())
    }

    companion object {
        private const val TAG = "Kitty.Projection"

        fun launch(context: Context) {
            val intent = Intent(context, ProjectionRequestActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
