package de.falkloewert.cameraapp.spike

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import de.falkloewert.cameraapp.spike.camera.HardwareCapabilityScanner
import de.falkloewert.cameraapp.spike.model.HardwareCapabilityReport
import de.falkloewert.cameraapp.spike.model.LiveTestResults
import de.falkloewert.cameraapp.spike.ui.tabs.DualCamTab
import de.falkloewert.cameraapp.spike.ui.tabs.PhotoExtensionsTab
import de.falkloewert.cameraapp.spike.ui.tabs.ProHighSpeedSphereTab
import de.falkloewert.cameraapp.spike.ui.tabs.ReportTab
import de.falkloewert.cameraapp.spike.ui.theme.SpikeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SpikeTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    SpikeRootScreen()
                }
            }
        }
    }
}

@Composable
private fun SpikeRootScreen() {
    val context = LocalContext.current
    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        cameraGranted = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(Unit) {
        if (!cameraGranted) {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
            )
        }
    }

    if (!cameraGranted) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Kamera-Zugriff für Hardware-Spike benötigt",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = {
                    permissionLauncher.launch(
                        arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                    )
                },
            ) {
                Text("Berechtigung erteilen")
            }
        }
        return
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    var scanNonce by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<HardwareCapabilityReport?>(null) }
    var liveResults by remember { mutableStateOf(LiveTestResults()) }

    LaunchedEffect(scanNonce) {
        report = HardwareCapabilityScanner.scan(context)
    }

    val navItems = listOf(
        "Report" to R.drawable.ic_tab_report,
        "Foto" to R.drawable.ic_tab_photo,
        "Dual-Cam" to R.drawable.ic_tab_dual,
        "Pro & 360°" to R.drawable.ic_tab_pro,
    )

    Scaffold(
        bottomBar = {
            NavigationBar {
                navItems.forEachIndexed { idx, (label, iconRes) ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Icon(painter = painterResource(iconRes), contentDescription = label) },
                        label = { Text(label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        val tabModifier = Modifier.padding(innerPadding)
        when (selectedTab) {
            0 -> ReportTab(
                report = report,
                liveResults = liveResults,
                onRescan = {
                    report = null
                    scanNonce += 1
                },
                modifier = tabModifier,
            )
            1 -> PhotoExtensionsTab(
                onPhotoLogged = { entry ->
                    liveResults = liveResults.copy(photoCaptures = liveResults.photoCaptures + entry)
                },
                modifier = tabModifier,
            )
            2 -> DualCamTab(
                onDualTelemetry = { status, backRange, frontRange ->
                    liveResults = liveResults.copy(
                        dualCamStatus = status,
                        dualCamBackZoomRange = backRange,
                        dualCamFrontZoomRange = frontRange,
                    )
                },
                onDualVideoStatus = { videoStatus ->
                    liveResults = liveResults.copy(dualCamVideoStatus = videoStatus)
                },
                modifier = tabModifier,
            )
            3 -> ProHighSpeedSphereTab(
                report = report,
                onProStatus = { status ->
                    liveResults = liveResults.copy(proInteropStatus = status)
                },
                onHighSpeedStatus = { status ->
                    liveResults = liveResults.copy(highSpeedRecordStatus = status)
                },
                onSphereStatus = { status ->
                    liveResults = liveResults.copy(immich360ExportStatus = status)
                },
                modifier = tabModifier,
            )
        }
    }
}
