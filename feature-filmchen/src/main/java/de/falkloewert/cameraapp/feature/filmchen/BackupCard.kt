package de.falkloewert.cameraapp.feature.filmchen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Reading the clips of an earlier install: photos and videos (Android 12: the whole shared storage, read only). */
val MEDIA_READ_PERMISSIONS: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

/** All of them, not only "selected photos" (Android 14), which would leave most old clips unreadable. */
fun Context.canReadAllMedia(): Boolean =
    MEDIA_READ_PERMISSIONS.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

/**
 * Above the Filmchen list after a reinstall: offers the backup of the earlier install ([BackupCard.OFFER]: asks for
 * the media permission, then the system's file picker opens in the backup's folder [pickerStart]), afterwards asks for
 * the permission as long as it is missing ([BackupCard.TAKEN]). Shows nothing otherwise.
 */
@Composable
fun FilmchenBackupCard(keeper: FilmchenBackupKeeper, pickerStart: Uri) {
    val context = LocalContext.current
    val card by keeper.card.collectAsStateWithLifecycle()
    var canRead by remember { mutableStateOf(context.canReadAllMedia()) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var declining by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        // Also allowed on the app's settings page: the old folders count from now on.
        val now = context.canReadAllMedia()
        if (now && !canRead && card == BackupCard.TAKEN) keeper.mediaAccessGranted()
        canRead = now
    }

    val picker = rememberLauncherForActivityResult(OpenInFolder(pickerStart)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        keeper.takeOver(uri.toString()) { result ->
            problem = when (result) {
                FilmchenBackupKeeper.TakeOver.DONE -> null
                FilmchenBackupKeeper.TakeOver.NOT_A_BACKUP -> R.string.filmchen_backup_not_a_backup
                FilmchenBackupKeeper.TakeOver.FAILED -> R.string.filmchen_backup_failed
            }
        }
    }
    // The file is picked either way: without the permission the Filmchen come back, their old clips show as missing.
    val forPicking = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        canRead = context.canReadAllMedia()
        picker.launch(arrayOf("*/*"))
    }
    var askedOnce by remember { mutableStateOf(false) }
    val forReading = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        canRead = context.canReadAllMedia()
        if (canRead) keeper.mediaAccessGranted()
        askedOnce = true
    }

    when {
        card == BackupCard.OFFER -> BackupCardFrame(
            title = stringResource(R.string.filmchen_backup_offer_title),
            text = stringResource(R.string.filmchen_backup_offer_text),
            problem = problem?.let { stringResource(it) },
            secondary = stringResource(R.string.filmchen_backup_decline) to { declining = true },
            primary = stringResource(R.string.filmchen_backup_take) to { forPicking.launch(MEDIA_READ_PERMISSIONS) },
        )
        card == BackupCard.TAKEN && !canRead -> BackupCardFrame(
            title = stringResource(R.string.filmchen_backup_access_title),
            text = stringResource(R.string.filmchen_backup_access_text),
            problem = null,
            secondary = null,
            primary = stringResource(R.string.filmchen_backup_access_allow) to {
                // Once refused for good, Android does not ask again: the app's settings page is the way.
                if (askedOnce) context.startActivity(appSettings(context)) else forReading.launch(MEDIA_READ_PERMISSIONS)
            },
        )
    }

    if (declining) {
        AlertDialog(
            onDismissRequest = { declining = false },
            title = { Text(stringResource(R.string.filmchen_backup_decline_title)) },
            text = { Text(stringResource(R.string.filmchen_backup_decline_text)) },
            confirmButton = {
                TextButton(onClick = {
                    declining = false
                    keeper.decline()
                }) { Text(stringResource(R.string.filmchen_backup_decline)) }
            },
            dismissButton = { TextButton(onClick = { declining = false }) { Text(stringResource(R.string.filmchen_cancel)) } },
        )
    }
}

@Composable
private fun BackupCardFrame(
    title: String,
    text: String,
    problem: String?,
    secondary: Pair<String, () -> Unit>?,
    primary: Pair<String, () -> Unit>,
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            if (problem != null) {
                Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                secondary?.let { (label, onClick) -> TextButton(onClick = onClick) { Text(label) } }
                TextButton(onClick = primary.second) { Text(primary.first) }
            }
        }
    }
}

/** The system's file picker, opened in [start]. */
private class OpenInFolder(private val start: Uri) : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(DocumentsContract.EXTRA_INITIAL_URI, start)
}

private fun appSettings(context: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
