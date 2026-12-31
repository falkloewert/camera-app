package de.falkloewert.cameraapp.v2

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.falkloewert.cameraapp.core.camera.CameraXEngine
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import de.falkloewert.cameraapp.core.camera.media.MediaNaming
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenStore
import de.falkloewert.cameraapp.core.media.filmchen.MediaStoreFilmchenBackupFile
import de.falkloewert.cameraapp.core.media.filmchen.MediaStoreFilmchenMedia
import de.falkloewert.cameraapp.core.media.gallery.MediaStoreCaptures
import de.falkloewert.cameraapp.feature.filmchen.export.FilmchenExporter
import de.falkloewert.cameraapp.feature.filmchen.FilmchenBackupKeeper
import de.falkloewert.cameraapp.feature.filmchen.FilmchenController
import de.falkloewert.cameraapp.feature.panorama.PanoramaQueue
import de.falkloewert.cameraapp.feature.panorama.PanoramaService
import de.falkloewert.cameraapp.v2.sweep.SweepCapability
import de.falkloewert.cameraapp.v2.sweep.SweepQueue
import de.falkloewert.cameraapp.v2.agent.AgentBridge
import de.falkloewert.cameraapp.v2.agent.AgentControl
import java.io.File
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme

/** Single activity: edge-to-edge Compose host, locked to portrait in the manifest. */
class MainActivity : ComponentActivity() {

    private val viewModel: CameraViewModel by viewModels { cameraViewModelFactory }
    private val developerStore by lazy { DeveloperStore(this) }
    private val agentControl by lazy { AgentControl(viewModel) }
    private val help by lazy {
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        HelpServices(
            log = appLog(this),
            reports = BugReportStore(File(filesDir, "fehlermeldungen")),
            update = UpdateModel(Updater(this), lifecycleScope, version),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appLog(this).start()
        help.update.checkIfDue()
        if (savedInstanceState == null) showSphere(intent)
        // Light system bar icons over the always dark viewfinder.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            CameraAppTheme {
                CameraApp(viewModel, developerStore, help)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showSphere(intent)
    }

    /** From the notification of a finished sphere. Any app can start this activity, so only media store entries. */
    private fun showSphere(intent: Intent) {
        val uri = intent.getStringExtra(PanoramaService.EXTRA_SPHERE)?.takeIf { it.startsWith("content://media/") }
        if (uri != null) viewModel.showSphere(uri)
    }

    // Only while visible: in the background the camera is unbound and the commands would act on nothing.
    override fun onStart() {
        super.onStart()
        AgentBridge.target = agentControl
        PanoramaQueue.resume(this)
        SweepQueue.resume(this)
    }

    override fun onStop() {
        if (AgentBridge.target === agentControl) AgentBridge.target = null
        viewModel.flushPendingSettings()
        appLog(this).flushAsync()
        super.onStop()
    }
}

/** Where this app saves: the debug build has an album of its own, so tests never touch the release app's captures. */
internal val Context.cameraMedia get() = MediaConfig(albumName = getString(R.string.album_name), fileNamePrefix = "FK")

/**
 * Real engine, saved to `Pictures/Falks Kamera` and `Movies/Falks Kamera` ([cameraMedia]; Filmchen clips in `Movies/Falks
 * Kamera/Filmchen/<folder>`, their manifests in the app's files with a backup in `Documents/Falks Kamera`; exported films next to the videos, clips for
 * editing apps in `Movies/Falks Kamera/Schnitt-Apps/<name>`), released with the ViewModel; the
 * settings sheet's choices come back from the last start. Without a light sensor there is no auto night.
 */
private val cameraViewModelFactory = viewModelFactory {
    initializer {
        val application = checkNotNull(this[APPLICATION_KEY]) as Application
        val store = PreferencesSettingsStore(application)
        val media = application.cameraMedia
        val stored = store.load()
        val engine = CameraXEngine(
            application, media, initialSettings = stored.camera, initialExposureEv = stored.exposureEv, initialWarmth = stored.warmth,
        )
        val filmchenMedia = MediaStoreFilmchenMedia(
            application,
            MediaNaming.relativePath(Environment.DIRECTORY_MOVIES, media),
            MediaNaming.relativePath(Environment.DIRECTORY_PICTURES, media),
        )
        val filmchenStore = FilmchenStore(File(application.filesDir, "filmchen"))
        val backupFile = MediaStoreFilmchenBackupFile(application, MediaNaming.relativePath(Environment.DIRECTORY_DOCUMENTS, media))
        val backup = FilmchenBackupKeeper(backupFile, application.filesDir)
        val sensors = application.getSystemService(SensorManager::class.java)
        CameraViewModel(
            engine,
            onRelease = engine::release,
            settingsStore = store,
            hasLightSensor = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT) != null,
            hasRotationVector = sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null,
            sweepAvailable = SweepCapability.available(application),
            filmchenFactory = { scope ->
                FilmchenController(engine, filmchenStore, filmchenMedia, scope, adoptNewFolders = backup::adoptNewFolders)
            },
            backup = backup,
            backupPickerStart = backupFile.pickerStart,
            exporter = FilmchenExporter.get(application, filmchenMedia, MediaNaming.relativePath(Environment.DIRECTORY_MOVIES, media)),
            captures = MediaStoreCaptures(
                application,
                MediaNaming.relativePath(Environment.DIRECTORY_MOVIES, media),
                MediaNaming.relativePath(Environment.DIRECTORY_PICTURES, media),
                filmchenMedia,
            ),
            initialSettings = stored,
        )
    }
}
