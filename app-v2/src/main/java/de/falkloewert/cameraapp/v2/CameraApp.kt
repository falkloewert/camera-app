package de.falkloewert.cameraapp.v2

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.media.filmchen.MediaConsent
import de.falkloewert.cameraapp.core.ui.components.LocalPillPlaces
import de.falkloewert.cameraapp.core.ui.components.PillPlaces
import de.falkloewert.cameraapp.core.ui.components.rememberModeBarState
import de.falkloewert.cameraapp.feature.filmchen.FilmchenBackupCard
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.FilmchenListScreen
import de.falkloewert.cameraapp.feature.filmchen.editor.FilmchenEditorScreen
import de.falkloewert.cameraapp.feature.filmchen.editor.SingleVideo
import de.falkloewert.cameraapp.feature.filmchen.export.ExportJob
import de.falkloewert.cameraapp.feature.filmchen.export.ExportSheet
import de.falkloewert.cameraapp.feature.filmchen.rememberDateText
import de.falkloewert.cameraapp.feature.gallery.GalleryScreen
import de.falkloewert.cameraapp.feature.panorama.PanoramaQueue
import de.falkloewert.cameraapp.feature.panorama.SphereViewer
import de.falkloewert.cameraapp.scan.rememberScans
import de.falkloewert.cameraapp.v2.sweep.SweepQueue
import kotlinx.coroutines.launch

/**
 * Root composable: permission flow, orientation sensor and the choice between the permission screen,
 * the viewfinder and the pages instead of it (gallery, Filmchen, Info & Hilfe). Camera is required, the microphone only adds sound to videos.
 */
@Composable
fun CameraApp(viewModel: CameraViewModel, developerStore: DeveloperStore, help: HelpServices) {
    val activity = LocalActivity.current ?: return
    val scans = rememberScans(activity, viewModel::onScanAvailable)
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val filmchenEditor by viewModel.filmchenEditor.collectAsStateWithLifecycle()
    val guided by viewModel.guided.collectAsStateWithLifecycle()
    val capabilities by viewModel.capabilities.collectAsStateWithLifecycle()
    val helpOpen by viewModel.helpOpen.collectAsStateWithLifecycle()
    val gallery by viewModel.gallery.collectAsStateWithLifecycle()
    val updateStatus by help.update.status.collectAsStateWithLifecycle()
    // Shared by the camera and the guided series, so a tap survives the change between them (#328).
    val modeBar = rememberModeBarState()
    // Camera and guided series replace each other a moment after the tap, once the leaving one stands still (#374).
    val handover = remember { ViewfinderHandover() }
    var shownGuided by remember { mutableStateOf(guided) }
    LaunchedEffect(guided) {
        if ((guided == null) != (shownGuided == null)) handover.leave(modeBar) else handover.stay()
        shownGuided = guided
    }
    val panorama by PanoramaQueue.work.collectAsStateWithLifecycle()
    LaunchedEffect(panorama.finished) {
        panorama.finished?.let { viewModel.panoramaSaved(it.uri, it.taken) }
    }
    val sweepWork by SweepQueue.work.collectAsStateWithLifecycle()
    LaunchedEffect(sweepWork.finished) {
        sweepWork.finished?.let { viewModel.panoramaSaved(it.uri, it.taken) }
    }
    val sphere by viewModel.sphere.collectAsStateWithLifecycle()
    sphere?.let { uri ->
        // A window of its own: within the camera's the picture stayed black (#330).
        Dialog(
            onDismissRequest = { viewModel.showSphere(null) },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val window = (LocalView.current.parent as DialogWindowProvider).window
            SideEffect {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
            }
            SphereViewer(uri.toUri()) { viewModel.showSphere(null) }
        }
    }
    val controller = viewModel.filmchen
    val filmchen = controller?.state?.collectAsStateWithLifecycle()?.value

    fun refreshPermissions(afterRequest: Boolean) = viewModel.onPermissionsChecked(
        camera = activity.permissionCheck(Manifest.permission.CAMERA),
        mic = activity.permissionCheck(Manifest.permission.RECORD_AUDIO),
        afterRequest = afterRequest,
    )

    // Permission that was asked again from the SETTINGS state: no rationale after it means the system really
    // will not ask, only then the settings open (a dismissed dialog also looks like "denied, no rationale").
    var askedFromSettings by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPermissions(afterRequest = true)
        val permission = askedFromSettings
        askedFromSettings = null
        if (permission != null && opensSettingsAfterRequest(true, activity.permissionCheck(permission))) {
            activity.openAppSettings()
        }
    }
    val requestPermissions = { launcher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }
    fun askAgainThenSettings(permission: String) {
        askedFromSettings = permission
        requestPermissions()
    }

    // The system's "Allow?" for clips of an earlier install (delete and restore after a reinstall).
    // The launched id survives Activity recreation; answerCurrent delivers the result even after recreation,
    // and markLaunched() prevents relaunching a spent IntentSender.
    val consent by MediaConsent.pending.collectAsStateWithLifecycle()
    var launchedConsentId by rememberSaveable { mutableStateOf<Long?>(null) }
    val consentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        MediaConsent.answerCurrent(it.resultCode == Activity.RESULT_OK)
        launchedConsentId = null
    }
    LaunchedEffect(consent?.id) {
        val request = consent
        if (request == null) {
            launchedConsentId = null
        } else if (launchedConsentId != request.id && request.markLaunched()) {
            launchedConsentId = request.id
            try {
                consentLauncher.launch(IntentSenderRequest.Builder(request.sender).build())
            } catch (e: Exception) {
                Log.w("Filmchen", "Consent launch failed: ${e.javaClass.simpleName}")
                request.answer(false)
                launchedConsentId = null
            }
        }
    }

    // Also catches the return from the system settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshPermissions(afterRequest = false) }
    // First start: ask right away, the explanation screen behind the dialog only matters after a denial.
    LaunchedEffect(state.access) { if (state.access == CameraAccess.ASK) requestPermissions() }

    // The activity handles configuration changes itself; a window the system rotated shifts the glyph angle.
    // A 180° flip (e.g. ROTATION_90 <-> 270 on large screens / multi-window) does not trigger a configuration change,
    // so DisplayListener catches it too.
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration) {
        viewModel.onDisplayRotation(activity.display?.rotation ?: Surface.ROTATION_0)
    }
    LifecycleStartEffect(activity) {
        val dm = activity.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                val display = activity.display ?: return
                if (display.displayId == displayId) viewModel.onDisplayRotation(display.rotation)
            }
        }
        dm?.registerDisplayListener(listener, null)
        viewModel.onDisplayRotation(activity.display?.rotation ?: Surface.ROTATION_0)
        onStopOrDispose { dm?.unregisterDisplayListener(listener) }
    }

    LifecycleStartEffect(activity) {
        val listener = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(orientation: Int) = viewModel.onDeviceOrientation(orientation)
        }
        if (listener.canDetectOrientation()) listener.enable()
        onStopOrDispose { listener.disable() }
    }

    // Ambient light for auto night, only while visible, measured on the side the lens looks to. To calibrate the
    // thresholds: `adb shell setprop log.tag.SceneLight DEBUG` logs every reading. Sensor lookup runs once per activity.
    val lightSensors = remember(activity) {
        val manager = activity.getSystemService(SensorManager::class.java)
        LightSensors(
            manager = manager,
            rear = manager?.let {
                lightSensorFor(LensFacing.BACK, it.getSensorList(Sensor.TYPE_ALL)) { s -> s.stringType }
            },
            default = manager?.getDefaultSensor(Sensor.TYPE_LIGHT),
        )
    }
    LifecycleStartEffect(activity, state.lens) {
        val sensors = lightSensors.manager
        val light = lightSensors.forLens(state.lens)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (Log.isLoggable(SCENE_LIGHT_TAG, Log.DEBUG)) Log.d(SCENE_LIGHT_TAG, "${event.sensor.stringType} ${event.values.joinToString()}")
                viewModel.onAmbientLight(event.values[0])
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        viewModel.startSceneLight()
        if (light != null && sensors != null) sensors.registerListener(listener, light, SensorManager.SENSOR_DELAY_NORMAL)
        onStopOrDispose {
            sensors?.unregisterListener(listener)
            viewModel.stopSceneLight()
        }
    }

    // The gallery stays as it was while the editor of a Filmchen shows instead; closed it forgets.
    val pages = rememberSaveableStateHolder()
    LaunchedEffect(gallery == null) { if (gallery == null) pages.removeState(GALLERY_PAGE) }

    // Pills that camera and guided series both have grow from one into the other (#374).
    val pillPlaces = remember { PillPlaces() }
    when (state.access) {
        CameraAccess.UNKNOWN -> Box(Modifier.fillMaxSize().background(Color.Black))
        // Instead of the camera, which unbinds meanwhile.
        CameraAccess.GRANTED -> if (scans.capturing) {
            ImmersiveStatusBar()
            scans.Capture(scanFooter().shutterBottom, viewModel::openScans)
        } else if (scans.viewing) {
            scans.Viewer()
        } else if (filmchenEditor != null && filmchen != null) {
            val folder = filmchenEditor?.folder
            val video = filmchenEditor?.video
            val editing = filmchen.all.firstOrNull { it.folder == folder && it.deletedAt == null }
            val madeFrom = filmchenEditor?.madeFrom
            val leave = {
                if (madeFrom != null && editing != null) {
                    // Untouched it goes away again, and with it this editor (below).
                    controller.undoProject(editing.folder, madeFrom.current, onKept = viewModel::closeFilmchenEditor)
                } else {
                    viewModel.closeFilmchenEditor()
                }
            }
            BackHandler(onBack = leave)
            when {
                // Waits for the start's reconcile, so the editor never saves over a stale manifest.
                !filmchen.scanned -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
                // One gallery video (#389): its draft is saved to the ViewModel only.
                video != null -> FilmchenEditorScreen(
                    filmchen = video.current,
                    name = "",
                    onSave = { _, next, _ -> viewModel.updateDraft(next) },
                    onSaveToGallery = { _, _ -> },
                    onBack = viewModel::closeFilmchenEditor,
                    onContinueFilming = {},
                    onExport = {},
                    onRename = { _, _ -> },
                    onInspectMissing = controller::inspectMissing,
                    onRestoreMissing = controller::restoreMissingClips,
                    onMediaAccessGranted = { viewModel.backup?.mediaAccessGranted() ?: controller.rescan() },
                    single = SingleVideo(
                        draft = video,
                        usedByProject = controller.needs(video.source.uri),
                        projects = filmchen.open.filterNot { it.clipsTrashed },
                        onAddToProject = { into, edited, adding, onFailed ->
                            controller.addToProject(into, edited) { done -> if (done != null) viewModel.addedToProject(done, adding) else onFailed() }
                        },
                    ),
                )
                editing == null -> LaunchedEffect(folder) { viewModel.backToVideo() }
                else -> FilmchenEditorScreen(
                    filmchen = editing,
                    name = FilmchenLabels.name(editing, rememberDateText()),
                    onSave = controller::replace,
                    onSaveToGallery = { uri, onDone -> controller.saveToGallery(editing.folder, uri, onDone) },
                    onBack = leave,
                    startAt = filmchenEditor?.at,
                    startAdding = filmchenEditor?.adding == true,
                    onContinueFilming = {
                        controller.choose(editing.folder)
                        viewModel.backToCamera()
                    },
                    onExport = { viewModel.exporter?.choose(editing.folder) },
                    onRename = controller::rename,
                    onInspectMissing = controller::inspectMissing,
                    onRelinkMissing = controller::relinkMissing,
                    onRestoreMissing = controller::restoreMissingClips,
                    onRestoreTrashedClips = { onFailed, onRestored ->
                        controller.restoreClips(editing.folder, onFailed = onFailed, onRestored = onRestored)
                    },
                    onMediaAccessGranted = {
                        viewModel.backup?.mediaAccessGranted() ?: controller.rescan()
                    },
                )
            }
        } else if (gallery != null) {
            pages.SaveableStateProvider(GALLERY_PAGE) {
                GalleryScreen(
                    start = gallery?.start,
                    captures = viewModel.galleryCaptures,
                    trash = viewModel.galleryTrash,
                    filmchenTab = gallery?.filmchenTab == true,
                    scansTab = gallery?.scansTab == true,
                    scans = if (scans.hasScans || ScreenMode.SCAN in state.modes || gallery?.scansTab == true) {
                        { scans.Gallery() }
                    } else null,
                    onScansTab = viewModel::openScans,
                    onFilmchenTab = viewModel::showFilmchenTab,
                    filmchen = {
                        if (filmchen != null) FilmchenListScreen(
                            state = filmchen,
                            onOpen = viewModel::openFilmchenEditor,
                            onExport = { folder -> viewModel.exporter?.choose(folder) },
                            onContinue = { folder ->
                                controller.choose(folder)
                                viewModel.backToCamera()
                            },
                            onSaveToGallery = { folder, onDone -> controller.saveToGallery(folder, onDone = onDone) },
                            onDuplicate = controller::duplicate,
                            onRename = controller::rename,
                            onDelete = controller::delete,
                            onRestore = controller::restore,
                            onTrashClips = controller::trashClips,
                            onRestoreClips = controller::restoreClips,
                            sizes = controller::sizes,
                            top = {
                                val backup = viewModel.backup
                                val pickerStart = viewModel.backupPickerStart
                                if (backup != null && pickerStart != null) FilmchenBackupCard(backup, pickerStart)
                            },
                        )
                    },
                    enhancing = sweepWork.pending,
                    onClose = viewModel::closeGallery,
                    onSphere = viewModel::showSphere,
                    onTrash = viewModel::setTrashed,
                    onDelete = viewModel::deleteForGood,
                    inFilmchen = { controller?.shows(it) == true },
                    onEditVideo = viewModel::openVideoEditor,
                    show = gallery?.show,
                    onShown = viewModel::galleryShown,
                )
            }
        } else if (helpOpen) {
            BackHandler(onBack = viewModel::closeHelp)
            HelpScreen(developerStore = developerStore, services = help, mode = state.screenMode, onBack = viewModel::closeHelp)
        } else {
            // Over both, so the bar does not flash up between them.
            ImmersiveStatusBar()
            CompositionLocalProvider(LocalPillPlaces provides pillPlaces) {
                val series = shownGuided
                if (series == ScreenMode.SCAN) ScanCameraScreen(viewModel, state, scans, modeBar, updateStatus is UpdateStatus.Available)
                else if (series != null) GuidedCamera(viewModel, state, series, leaving = guided == null, modeBar, handover, updateStatus is UpdateStatus.Available)
                else CameraScreen(
                    viewModel = viewModel,
                    // Everything already turns into the series that comes next.
                    state = guided?.takeIf { it.guided }?.let { next ->
                        val lens = capabilities.forFacing(if (next == ScreenMode.SPHERE) LensFacing.BACK else state.lens)
                        lens?.let { state.toward(next, it, capabilities.supportsDual) }
                    } ?: state,
                    modeBar = modeBar,
                    updateAvailable = updateStatus is UpdateStatus.Available,
                    handover = handover,
                    onMicHintClick = {
                        if (state.micAccess == CameraAccess.SETTINGS) {
                            askAgainThenSettings(Manifest.permission.RECORD_AUDIO)
                        } else {
                            requestPermissions()
                        }
                    },
                )
            }
        }
        else -> PermissionScreen(
            access = state.access,
            onAllow = requestPermissions,
            onOpenSettings = { askAgainThenSettings(Manifest.permission.CAMERA) },
        )
    }

    // Over every screen: after leaving the app, the running export or its result shows wherever it comes back to.
    val exporter = viewModel.exporter
    val exportJob = exporter?.job?.collectAsStateWithLifecycle()?.value
    // A saved single video: its editor closes under the result, the gallery shows the new file.
    val saved = exportJob as? ExportJob.Done
    LaunchedEffect(saved?.uris) {
        val video = saved?.plan?.video ?: return@LaunchedEffect
        viewModel.videoSaved(saved.uris.first(), replaced = video.replace && !saved.originalKept)
    }
    val scope = rememberCoroutineScope()
    if (exporter != null && exportJob != null && filmchen != null) {
        ExportSheet(
            job = exportJob,
            filmchen = filmchen.all.firstOrNull { it.folder == exportJob.folder },
            all = filmchen.all,
            albumName = exporter.albumName,
            exporter = exporter,
            clipsNotTrashed = filmchen.clipsNotTrashed,
            onTrashClips = { folder -> controller?.trashClips(folder) },
            // With Android's question: the original is not this install's.
            onTrashOriginal = { uri ->
                scope.launch { if (viewModel.setTrashed(listOf(uri), trashed = true).isNotEmpty()) exporter.originalTrashed() }
            },
        )
    }
}

private const val GALLERY_PAGE = "gallery"

private fun Activity.permissionCheck(permission: String) = PermissionCheck(
    granted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED,
    showRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, permission),
)

private fun Activity.openAppSettings() =
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

/** Cached light sensors for an activity so lens flips never re-query `SensorManager.getSensorList`. */
private class LightSensors(
    val manager: SensorManager?,
    val rear: Sensor?,
    val default: Sensor?,
) {
    fun forLens(lens: LensFacing): Sensor? =
        if (lens == LensFacing.BACK) rear ?: default else default
}

/** Log tag of the ambient light readings, see the light sensor in [CameraApp]. */
private const val SCENE_LIGHT_TAG = "SceneLight"
