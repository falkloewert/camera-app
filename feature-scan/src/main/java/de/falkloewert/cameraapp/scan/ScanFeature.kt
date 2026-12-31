package de.falkloewert.cameraapp.scan

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.opengl.GLSurfaceView
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Session
import kotlinx.coroutines.*
import java.io.File

@Composable
fun rememberScans(activity: Activity, available: (Boolean) -> Unit): ScanFeature {
    val scope = rememberCoroutineScope()
    val scans = remember(activity) { ScanFeature(activity, scope) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, scans) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                val ar = ArCoreApk.getInstance()
                var status = ar.checkAvailability(activity)
                while (status.isTransient) {
                    delay(200)
                    status = ar.checkAvailability(activity)
                }
                available(status == ArCoreApk.Availability.SUPPORTED_INSTALLED)
            }
            scans.watch()
        }
    }
    return scans
}

/** The camera app has no Surface around it: without this, text and icons on the black screens are black. */
@Composable
private fun OnBlack(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)

/** One library for the camera, the gallery and the transfer service's progress. */
class ScanFeature internal constructor(private val activity: Activity, private val scope: CoroutineScope) {
    private val library = ScanLibrary(activity.applicationContext, scope)
    val hasScans get() = library.entries.isNotEmpty()
    val viewing get() = library.points != null
    var capturing by mutableStateOf(false)
        private set
    private var message by mutableIntStateOf(0)

    internal suspend fun watch() {
        val imported = withContext(Dispatchers.IO) {
            runCatching { activity.getExternalFilesDir(null)?.let { ScanImport.receive(it.resolve("scan-import"), activity.filesDir) } }
        }
        if (imported.isFailure) library.importFailed()
        library.refresh()
        library.watch()
    }

    @Composable
    fun Viewer() = OnBlack {
        val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        val points = library.points ?: return@OnBlack
        ScanScreen(library, points, develop = { entry, preset, computer ->
            library.develop(entry, preset, computer)
            if (Build.VERSION.SDK_INT >= 33) request.launch(Manifest.permission.POST_NOTIFICATIONS)
        }, share = { file ->
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", File(checkNotNull(file.path)))
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(null, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(send, activity.getString(R.string.share)))
        })
    }

    @Composable
    fun Gallery() = ScanList(library)

    @Composable
    fun Thumbnail() {
        val entry = library.entries.firstOrNull()
        val points by produceState(emptyList<Point>(), entry) { value = entry?.let { library.read(it) }.orEmpty() }
        if (points.isNotEmpty()) CloudView(points, Modifier.fillMaxSize())
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun Preview(
        onBack: () -> Unit,
        controls: @Composable (ready: Boolean, start: () -> Unit, settings: () -> Unit) -> Unit,
    ) = OnBlack {
        var settings by remember { mutableStateOf(false) }
        var pairing by remember { mutableStateOf(false) }
        var ready by remember { mutableStateOf(false) }
        BackHandler(onBack = { if (!pairing) onBack() })
        if (pairing) {
            PairComputerScreen(true, library.pairingBusy, library.pairingError,
                onPair = { library.pairComputer(it) { pairing = false } },
                onClose = { library.clearPairingError(); pairing = false })
            return@OnBlack
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            ScanPreview(onReady = { ready = it }, onFailure = { message = R.string.failed })
            controls(ready && !library.busy, {
                if (ready && !library.busy && !settings) {
                    message = 0
                    capturing = true
                }
            }, { settings = true })
            if (message != 0) Text(stringResource(message), Modifier.align(Alignment.Center)
                .background(MaterialTheme.colorScheme.surface).padding(16.dp))
        }
        if (settings) {
            val links = LocalUriHandler.current
            ModalBottomSheet(onDismissRequest = { settings = false }) {
                LazyColumn(Modifier.padding(horizontal = 16.dp).navigationBarsPadding(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    item { Text(stringResource(R.string.scan_settings), style = MaterialTheme.typography.titleLarge) }
                    item {
                        Box(Modifier.testTag("SCAN_COMPUTER")) {
                            ComputerRow(library.companion, library.pcOnline, {
                                settings = false
                                pairing = true
                            }, library::removeComputer)
                        }
                    }
                    item { Text(stringResource(R.string.storage), style = MaterialTheme.typography.bodyMedium) }
                    item { Text(stringResource(R.string.services), style = MaterialTheme.typography.bodySmall) }
                    item { TextButton(onClick = { links.openUri("https://policies.google.com/privacy") }) {
                        Text(stringResource(R.string.privacy))
                    } }
                }
            }
        }
    }

    /** This screen replaces every CameraX owner until the session has closed, including on Back or Home. */
    @Composable
    fun Capture(shutterBottom: Dp, onSaved: () -> Unit) = OnBlack {
        val end = remember { CompletableDeferred<String>() }
        var view by remember { mutableStateOf<GLSurfaceView?>(null) }
        var guide by remember { mutableStateOf(Guide()) }
        var renderer by remember { mutableStateOf<ScanRenderer?>(null) }
        val owner = LocalLifecycleOwner.current
        BackHandler { end.complete("back") }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { end.complete("background") }
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val surface = view
            if (surface == null) CircularProgressIndicator()
            else Viewfinder(surface, guide, { renderer?.pause(it) }, shutterBottom) { end.complete(it) }
        }
        LaunchedEffect(end) {
            var session: Session? = null
            var recorder: CaptureRecorder? = null
            var reason = "background"
            try {
                ProcessCameraProvider.awaitInstance(activity).awaitRelease(activity)
                if (end.isCompleted || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
                withContext(Dispatchers.IO) { session = openScanCamera(activity.applicationContext) }
                if (end.isCompleted) return@LaunchedEffect
                val capture = CaptureRecorder(activity.filesDir)
                recorder = capture
                val probe = ScanRenderer(checkNotNull(session), { activity.display?.rotation ?: 0 },
                    publish = { frame -> activity.runOnUiThread { if (!end.isCompleted) guide = frame } },
                    failure = { end.complete("error") }, capture = capture)
                renderer = probe
                view = GLSurfaceView(activity).apply {
                    keepScreenOn = true
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 0, 16, 0)
                    setRenderer(probe)
                }
                reason = end.await()
            } catch (e: TimeoutCancellationException) {
                reason = "timeout"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reason = "error"
            } finally {
                end.complete(reason)
                view?.onPause()
                view = null
                val probe = renderer
                val points = probe?.result().orEmpty()
                val report = probe?.report(reason) ?: "end=$reason\n"
                probe?.close()
                withContext(NonCancellable + Dispatchers.IO) {
                    session?.let { runCatching { it.pause() }; runCatching { it.close() } }
                }
                fun reportCapture(summary: String) {
                    scope.launch(Dispatchers.IO + NonCancellable) {
                        runCatching { ScanReport.save(activity.filesDir, report + summary) }
                    }
                }
                if (points.isNotEmpty()) {
                    library.saveCapture(points, recorder, probe?.elapsedMs() ?: 0L, ::reportCapture)
                    onSaved()
                } else {
                    recorder?.discard()
                    reportCapture("capturePackage=empty\n")
                    message = when (reason) {
                        "error", "timeout" -> R.string.failed
                        "stop" -> R.string.empty
                        else -> 0
                    }
                }
                capturing = false
            }
        }
    }
}
