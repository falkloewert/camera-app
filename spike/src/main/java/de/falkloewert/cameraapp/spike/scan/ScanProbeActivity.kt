package de.falkloewert.cameraapp.spike.scan

import android.Manifest
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import de.falkloewert.cameraapp.spike.ui.theme.SpikeTheme

private enum class Route(val label: String, val hint: String) {
    OBJECT("Objekt", "Geh langsam um das Objekt. Halte es in der Mitte und wechsle die Höhe."),
    ROOM("Raum", "Geh an den Wänden entlang. Zeige jede Ecke aus zwei Richtungen."),
}

/** The report tab owns no camera. Only this activity opens ARCore, never alongside a CameraX tab. */
class ScanProbeActivity : ComponentActivity() {
    private var availability by mutableStateOf<ArCoreApk.Availability?>(null)
    private var preview by mutableStateOf<GLSurfaceView?>(null)
    private var message by mutableStateOf("")
    private var details by mutableStateOf("")
    private var route by mutableStateOf<Route?>(null)
    private var finishingRoom by mutableStateOf(false)
    private var overview by mutableStateOf(false)
    private var session: Session? = null
    private var renderer: ScanRenderer? = null
    private var pendingInstall: Route? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SpikeTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.safeDrawingPadding().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("3D-Scan · Kameratest", style = MaterialTheme.typography.titleLarge)
                        preview?.let { view ->
                            AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().weight(1f))
                            Button(onClick = { endMeasurement(view) }, enabled = !finishingRoom) {
                                Text(if (overview) "Übersicht schließen" else "Messung beenden")
                            }
                        }
                        Column(
                            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (preview == null) {
                                Text("Pro Testart bleiben die letzten Messwerte auf diesem Gerät. Es werden keine Bilder gespeichert.")
                                val uri = LocalUriHandler.current
                                Text("Der Test nutzt Google Play-Dienste für AR (ARCore) von Google.")
                                TextButton(onClick = { uri.openUri("https://policies.google.com/privacy") }) {
                                    Text("Datenschutzerklärung von Google")
                                }
                                val status = availability
                                when {
                                    status == null -> Text("Prüfe ARCore…")
                                    status.isSupported -> {
                                        if (status != ArCoreApk.Availability.SUPPORTED_INSTALLED) {
                                            Text("Beim Start wird die Installation oder Aktualisierung von ARCore angeboten.")
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Route.entries.forEach { path ->
                                                Button(onClick = { start(path) }) { Text(path.label) }
                                            }
                                        }
                                    }
                                    else -> {
                                        Text("ARCore ist nicht verfügbar ($status).")
                                        TextButton(onClick = { checkSupport() }) { Text("Erneut prüfen") }
                                    }
                                }
                            }
                            if (overview) {
                                Text("Räumliche Skizze · Nur gemessene Bereiche")
                            } else if (preview != null) {
                                route?.let { Text("${it.label} · ${it.hint}") }
                            }
                            if (details.isNotEmpty()) Text(details)
                            if (message.isNotEmpty()) Text(message)
                        }
                        OutlinedButton(onClick = { finish() }) { Text("Zurück zum Report") }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val path = pendingInstall
        pendingInstall = null
        if (path == null) checkSupport() else start(path, false)
    }

    private fun checkSupport() {
        availability = null
        ArCoreApk.getInstance().checkAvailabilityAsync(this) { result ->
            runOnUiThread { availability = result }
        }
    }

    private fun start(path: Route, offerInstall: Boolean = true) {
        if (session != null) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            message = "Kamerazugriff fehlt. Bitte im Report freigeben."
            return
        }
        try {
            val status = ArCoreApk.getInstance().requestInstall(this, offerInstall)
            if (status == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                pendingInstall = path
                return
            }
            val active = Session(this)
            session = active
            route = path
            val depth = active.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
            val room = if (path == Route.ROOM && active.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY)) {
                active.configure(active.config.apply { depthMode = Config.DepthMode.RAW_DEPTH_ONLY })
                RoomScan()
            } else null
            details = when {
                room != null -> "Bewege dich seitlich. Die Punkte verbinden sich bei einem zweiten Blickwinkel."
                path == Route.ROOM -> "Ohne Tiefendaten ist nur die Positionsmessung möglich."
                depth -> "Tiefenfunktion verfügbar"
                else -> "Tiefenfunktion nicht verfügbar"
            }
            message = "Kamera startet…"
            active.resume()
            val displayRotation = display?.rotation ?: 0
            val probe = ScanRenderer(
                active, { display?.rotation ?: displayRotation },
                room = room,
                settled = { runOnUiThread {
                    if (overview) preview?.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                } },
                publish = { text -> runOnUiThread { if (session === active) message = text } },
                fail = { error -> runOnUiThread { if (session === active || (room != null && renderer?.room === room)) failed(error) } },
            )
            renderer = probe
            preview = GLSurfaceView(this).apply {
                setEGLContextClientVersion(2)
                setRenderer(probe)
            }
        } catch (error: Exception) {
            failed(error)
        }
    }

    private fun endMeasurement(view: GLSurfaceView) {
        val probe = renderer ?: return
        val room = probe.room
        if (room == null || overview) {
            stop("Messung beendet")
            return
        }
        finishingRoom = true
        // Switch the renderer before releasing ARCore. No more Session.update calls after this event.
        view.queueEvent {
            val result = runCatching { probe.finishRoom() }
            runOnUiThread {
                if (renderer !== probe) return@runOnUiThread
                finishingRoom = false
                if (result.getOrNull() != true) {
                    stop("Keine Raumübersicht verfügbar")
                } else {
                    saveReport(probe, "Übersicht")
                    overview = true
                    details = room.summary()
                    message = probe.stats.report()
                    releaseSession()
                }
            }
        }
    }

    private fun failed(error: Exception) {
        stop("Kameratest fehlgeschlagen (${error.javaClass.simpleName})")
        checkSupport()
    }

    override fun onPause() {
        if (preview != null || session != null) stop("Messung unterbrochen")
        super.onPause()
    }

    // Called only after the GL thread has stopped updating stats. Keep counts, never poses or photos.
    private fun saveReport(probe: ScanRenderer, reason: String) {
        val path = route ?: return
        getSharedPreferences("scan-stats", MODE_PRIVATE).edit {
            putString(path.name, "${System.currentTimeMillis()} $reason\n${probe.diagnostics()}")
        }
    }

    private fun stop(reason: String) {
        // Wait for the GL thread to finish its last update before pausing and releasing ARCore.
        preview?.onPause()
        preview = null
        if (!overview) renderer?.let { saveReport(it, reason) }
        message = listOfNotNull(reason, renderer?.stats?.report()).joinToString("\n")
        renderer = null
        finishingRoom = false
        overview = false
        releaseSession()
    }

    private fun releaseSession() {
        val active = session ?: return
        session = null
        active.pause()
        Thread { active.close() }.start()
    }
}
