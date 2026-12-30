package de.falkloewert.cameraapp.scan

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.UnavailableException
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import java.util.EnumSet

class ScanActivity : ComponentActivity() {
    private var surface by mutableStateOf<GLSurfaceView?>(null)
    private var guide by mutableStateOf(Guide())
    private var message by mutableIntStateOf(0)
    private var pairing by mutableStateOf(false)
    @Volatile private var currentStyle = OverlayStyle.DARK_HATCH
    private var overlayStyle by mutableStateOf(OverlayStyle.DARK_HATCH)
    private val library by lazy { ScanLibrary(applicationContext, lifecycleScope) }
    private var session: Session? = null
    private var renderer: RoomRenderer? = null
    private var recorder: CaptureRecorder? = null
    private var installing = false
    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) start() else message = R.string.permission
    }

    // The answer does not matter: without it the run goes on, only its progress is missing outside the app.
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { library.watch() } }
        setContent {
            CameraAppTheme {
                Surface {
                    val view = surface
                    val points = library.points
                    when {
                        view != null -> Viewfinder(
                            view = view,
                            guide = guide,
                            overlayStyle = overlayStyle,
                            onCycleStyle = {
                                val next = overlayStyle.next()
                                overlayStyle = next
                                currentStyle = next
                            },
                            stop = { stop(it) },
                        )
                        pairing -> PairComputerScreen(
                            hasCameraPermission = hasPermission(),
                            busy = library.pairingBusy,
                            errorText = library.pairingError,
                            onPair = { uri -> library.pairComputer(uri) { pairing = false } },
                            onClose = { library.clearPairingError(); pairing = false },
                        )
                        points != null -> ScanScreen(
                            library = library,
                            points = points,
                            develop = ::develop,
                            share = ::shareRoom,
                            restart = { library.close(); start() },
                        )
                        else -> Welcome(
                            library = library,
                            message = message,
                            start = { start() },
                            pair = { library.clearPairingError(); pairing = true },
                            settings = {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (library.points == null) library.refresh()
        if (installing) {
            installing = false
            start(false)
        } else if (message == R.string.permission && hasPermission()) message = 0
    }

    private fun develop(scan: SavedScan, preset: Preset, remote: ReachableComputer?) {
        library.develop(scan, preset, remote)
        if (Build.VERSION.SDK_INT >= 33) requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun shareRoom(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    private fun hasPermission() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun start(offerInstall: Boolean = true) {
        if (session != null || installing) return
        // Both need the GPU, and a stuttering camera loses its position.
        if (library.run?.running == true) {
            message = R.string.busy_developing
            return
        }
        if (!hasPermission()) {
            requestCamera.launch(Manifest.permission.CAMERA)
            return
        }
        message = 0
        val status = try {
            ArCoreApk.getInstance().requestInstall(this, offerInstall)
        } catch (_: Exception) {
            // The installer can also throw a runtime exception on devices without the Play Store.
            saveReport("end=unavailable")
            message = R.string.unsupported
            return
        }
        if (status == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
            installing = true
            return
        }
        try {
            val active = Session(this)
            session = active
            if (!active.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                release()
                saveReport("end=unsupported")
                message = R.string.unsupported
                return
            }
            selectHighResCameraConfig(active)
            active.configure(active.config.apply {
                depthMode = Config.DepthMode.AUTOMATIC
                planeFindingMode = Config.PlaneFindingMode.DISABLED
            })
            active.resume()
            guide = Guide()
            val capture = CaptureRecorder(filesDir)
            recorder = capture
            val probe = RoomRenderer(
                active, { display?.rotation ?: 0 }, resources.displayMetrics.density,
                style = { currentStyle },
                publish = { runOnUiThread { if (session === active) guide = it } },
                failure = { runOnUiThread {
                    if (session === active) {
                        stop("error")
                        if (library.points == null) message = R.string.failed
                    }
                } },
                capture = capture,
            )
            renderer = probe
            surface = GLSurfaceView(this).apply {
                keepScreenOn = true
                setEGLContextClientVersion(2)
                setRenderer(probe)
            }
        } catch (e: Exception) {
            release()
            saveReport("end=startError")
            message = if (e is UnavailableException) R.string.unsupported else R.string.failed
        }
    }

    private fun selectHighResCameraConfig(active: Session) {
        val preferred = runCatching {
            active.getSupportedCameraConfigs(
                CameraConfigFilter(active).apply {
                    facingDirection = CameraConfig.FacingDirection.BACK
                    targetFps = EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30)
                },
            )
        }.getOrDefault(emptyList())
        val configs = preferred.ifEmpty {
            runCatching {
                active.getSupportedCameraConfigs(
                    CameraConfigFilter(active).apply {
                        facingDirection = CameraConfig.FacingDirection.BACK
                    },
                )
            }.getOrDefault(emptyList())
        }
        val best = configs
            .filter { it.imageSize.width * it.imageSize.height <= 2_500_000 }
            .maxByOrNull { it.imageSize.width * it.imageSize.height }
            ?: configs.minByOrNull { it.imageSize.width * it.imageSize.height }
        if (best != null) {
            runCatching { active.cameraConfig = best }
                .onFailure { Log.w("RoomScan", "Could not apply high-res camera config", it) }
        }
    }

    override fun onPause() {
        if (surface != null) stop("pause")
        super.onPause()
    }

    private fun stop(reason: String) {
        val view = surface ?: return
        view.onPause()
        val points = renderer?.result().orEmpty()
        val summary = renderer?.report(reason).orEmpty()
        val durationMs = renderer?.elapsedMs() ?: 0L
        val activeRecorder = recorder
        recorder = null
        release()
        if (points.isEmpty()) {
            activeRecorder?.discard()
            saveReport(summary + "capturePackage=empty\n")
            message = R.string.empty
        } else {
            // Also after a call or an error: the photos so far can still make a room.
            library.saveCapture(points, activeRecorder, durationMs) { saveReport(summary + it) }
        }
    }

    private fun saveReport(text: String) {
        lifecycleScope.launch(Dispatchers.IO + NonCancellable) {
            runCatching { ScanReport.save(filesDir, text) }
                .onFailure { Log.w("RoomScan", "Could not save diagnostics") }
        }
    }

    private fun release() {
        surface = null
        renderer = null
        recorder?.discard()
        recorder = null
        val active = session ?: return
        session = null
        active.pause()
        Thread { active.close() }.start()
    }
}
