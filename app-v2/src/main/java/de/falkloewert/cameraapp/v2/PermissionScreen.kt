package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.components.CameraBrandMark
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing

/**
 * Explains why the camera is needed and offers the way forward: ask (again) or, after a permanent
 * denial, the app settings. Shown behind the system dialog on first start.
 */
@Composable
fun PermissionScreen(
    access: CameraAccess,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val blocked = access == CameraAccess.SETTINGS
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(CameraSpacing.Xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CameraBrandMark(size = 96.dp, contentDescription = null)
        Spacer(Modifier.height(CameraSpacing.Lg))
        Text(
            text = stringResource(R.string.permission_title),
            style = MaterialTheme.typography.headlineSmall,
            color = scheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(CameraSpacing.Sm))
        Text(
            text = stringResource(
                when (access) {
                    CameraAccess.RETRY -> R.string.permission_retry_body
                    CameraAccess.SETTINGS -> R.string.permission_settings_body
                    else -> R.string.permission_body
                },
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(CameraSpacing.Xl))
        Button(onClick = if (blocked) onOpenSettings else onAllow) {
            Text(
                text = stringResource(
                    when (access) {
                        CameraAccess.RETRY -> R.string.permission_retry
                        CameraAccess.SETTINGS -> R.string.permission_open_settings
                        else -> R.string.permission_allow
                    },
                ),
            )
        }
    }
}
