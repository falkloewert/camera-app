package de.falkloewert.cameraapp.v2

import android.os.BatteryManager
import android.os.PowerManager
import android.text.format.DateFormat
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

internal fun formatStackTime(elapsedMs: Long): String {
    val seconds = elapsedMs.coerceAtLeast(0L) / 1000
    return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
}

/** The black layer consumes the entire wake tap, including at the shutter's location. */
@Composable
internal fun LongExposureOverlay(elapsedMs: Long, asleep: Boolean, wake: () -> Unit) {
    val context = LocalContext.current
    val window = LocalActivity.current?.window
    var charge by remember { mutableStateOf<Int?>(null) }
    var hot by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        val battery = context.getSystemService(BatteryManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        while (true) {
            charge = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            hot = (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_MODERATE
            delay(5_000)
        }
    }
    DisposableEffect(window, asleep) {
        val previous = window?.attributes?.screenBrightness
        if (window != null && asleep) {
            window.attributes = window.attributes.apply { screenBrightness = 0.02f }
        }
        onDispose {
            if (asleep && window != null && previous != null) {
                window.attributes = window.attributes.apply { screenBrightness = previous }
            }
        }
    }
    val low = (charge ?: 100) <= 15
    val warning = listOfNotNull(
        stringResource(R.string.long_hot).takeIf { hot },
        stringResource(R.string.long_low).takeIf { low },
    ).joinToString(" · ")
    Box(Modifier.fillMaxSize()) {
        FadeAway(true.takeUnless { asleep }, Modifier.align(Alignment.TopCenter).padding(top = 72.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.night_hold_still), color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.background(CameraChromeColors.overlayContainer, CircleShape)
                        .padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
                )
                Text(
                    formatStackTime(elapsedMs), style = MaterialTheme.typography.displayMedium, fontSize = 32.sp,
                    color = Color.White, maxLines = 1, modifier = Modifier.testTag("LONG_EXPOSURE_TIME"),
                )
                StackWarning(warning)
            }
        }
        FadeAway(true.takeIf { asleep }) {
            val clock = remember(context) { DateFormat.getTimeFormat(context) }
            val time = remember(elapsedMs / 1000) { clock.format(Date()) }
            Column(
                Modifier.fillMaxSize().background(Color.Black).testTag("LONG_EXPOSURE_SAVER")
                    .clickable(onClickLabel = stringResource(R.string.long_wake), onClick = wake),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
                    Icon(painterResource(R.drawable.ic_light_trails), null, tint = Color.LightGray, modifier = Modifier.size(24.dp))
                    Text(time, style = MaterialTheme.typography.headlineMedium, color = Color.LightGray)
                    charge?.let { Text("$it %", color = Color.LightGray) }
                    val on = elapsedMs / 1000 % 2 == 0L
                    Box(Modifier.size(12.dp).background(if (on) Color.Red else Color.Transparent, CircleShape))
                }
                Text(formatStackTime(elapsedMs), style = MaterialTheme.typography.titleLarge, color = Color.Gray)
                StackWarning(warning)
            }
        }
    }
}

@Composable
private fun StackWarning(warning: String) {
    FadeAway(warning.takeIf { it.isNotEmpty() }) {
        Text(it, color = CameraChromeColors.cameraAccent, modifier = Modifier
            .background(CameraChromeColors.overlayContainer, CircleShape).padding(CameraSpacing.Sm))
    }
}
