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
                            Button(onClick = { stop("Messung beendet") }) { Text("Messung beenden") }
                        }
                        Column(
                            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (preview == null) {
                                Text("Teste die Positionsmessung. Es werden keine Bilder gespeichert.")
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
                            route?.let { Text("${it.label} · ${it.hint}") }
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
            details = "Tiefenfunktion " + if (depth) "verfügbar" else "nicht verfügbar"
            message = "Kamera startet…"
            active.resume()
            val displayRotation = display?.rotation ?: 0
            val probe = ScanRenderer(
                active, { display?.rotation ?: displayRotation },
                publish = { text -> runOnUiThread { if (session === active) message = text } },
                fail = { error -> runOnUiThread { if (session === active) failed(error) } },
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

    private fun failed(error: Exception) {
        stop("Kameratest fehlgeschlagen (${error.javaClass.simpleName})")
        checkSupport()
    }

    override fun onPause() {
        if (session != null) stop("Messung unterbrochen")
        super.onPause()
    }

    private fun stop(reason: String) {
        // Wait for the GL thread to finish its last update before pausing and releasing ARCore.
        preview?.onPause()
        preview = null
        message = listOfNotNull(reason, renderer?.stats?.report()).joinToString("\n")
        renderer = null
        val active = session ?: return
        session = null
        active.pause()
        Thread { active.close() }.start()
    }
}
