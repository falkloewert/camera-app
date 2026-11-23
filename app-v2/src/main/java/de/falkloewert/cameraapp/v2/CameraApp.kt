package de.falkloewert.cameraapp.v2

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.OrientationEventListener
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.CaptureMode

/**
 * Root composable: permission flow, orientation sensor and the choice between the permission screen
 * and the viewfinder. Camera is required, the microphone only adds sound to videos.
 */
@Composable
fun CameraApp(viewModel: CameraViewModel) {
    val activity = LocalActivity.current ?: return
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    fun refreshPermissions(afterRequest: Boolean) = viewModel.onPermissionsChecked(
        camera = activity.permissionCheck(Manifest.permission.CAMERA),
        mic = activity.permissionCheck(Manifest.permission.RECORD_AUDIO),
        afterRequest = afterRequest,
    )

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPermissions(afterRequest = true)
    }
    val requestPermissions = { launcher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }

    // Also catches the return from the system settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshPermissions(afterRequest = false) }
    // First start: ask right away, the explanation screen behind the dialog only matters after a denial.
    LaunchedEffect(state.access) { if (state.access == CameraAccess.ASK) requestPermissions() }

    LifecycleStartEffect(activity) {
        val listener = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(orientation: Int) = viewModel.onDeviceOrientation(orientation)
        }
        if (listener.canDetectOrientation()) listener.enable()
        onStopOrDispose { listener.disable() }
    }

    when (state.access) {
        CameraAccess.UNKNOWN -> Box(Modifier.fillMaxSize().background(Color.Black))
        CameraAccess.GRANTED -> CameraScreen(
            viewModel = viewModel,
            state = state,
            onMicHintClick = {
                if (state.micAccess == CameraAccess.SETTINGS) activity.openAppSettings() else requestPermissions()
            },
        )
        else -> PermissionScreen(
            access = state.access,
            onAllow = requestPermissions,
            onOpenSettings = activity::openAppSettings,
        )
    }
}

private fun Activity.permissionCheck(permission: String) = PermissionCheck(
    granted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED,
    showRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, permission),
)

private fun Activity.openAppSettings() =
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

/** Opens the capture in the user's gallery app; false when no app handles it. */
internal fun openInGallery(context: Context, media: SavedMedia): Boolean {
    val mimeType = if (media.mode == CaptureMode.PHOTO) "image/jpeg" else "video/mp4"
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(media.uri.toUri(), mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
