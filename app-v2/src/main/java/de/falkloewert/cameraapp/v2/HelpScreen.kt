package de.falkloewert.cameraapp.v2

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The public repository; the app is open source (#138). */
private const val REPOSITORY_URL = "https://github.com/falkloewert/camera-app"

/**
 * Info & Hilfe (#138) behind the „?“ over the viewfinder: general things, the camera settings stay behind the gear.
 * M3 list groups in the neutral scheme. Seven taps on „Version“ unlock the developer area with the agent control
 * (#151, docs/agent-steuerung.md).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpScreen(developerStore: DeveloperStore, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    // Only the newest: fast taps on „Version“ must not queue up „7 more“, „6 more“, ...
    var shown by remember { mutableStateOf<Job?>(null) }
    fun message(text: String) {
        shown?.cancel()
        shown = scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }
    var developer by remember { mutableStateOf(developerStore.load()) }
    fun update(next: DeveloperSettings) {
        developerStore.save(next)
        developer = next
    }
    val unlock = remember(developer.unlocked) { DeveloperUnlock(developer.unlocked) }
    val version = remember {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName.orEmpty() to PackageInfoCompat.getLongVersionCode(info)
    }

    val resources = LocalResources.current
    val leftText = { taps: Int -> resources.getQuantityString(R.plurals.help_unlock_left, taps, taps) }
    val nowOn = stringResource(R.string.help_unlock_done)
    val alreadyOn = stringResource(R.string.help_unlock_already)
    val noBrowser = stringResource(R.string.help_no_browser)

    Scaffold(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.help)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = stringResource(R.string.help_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
            verticalArrangement = Arrangement.spacedBy(CameraSpacing.Lg),
        ) {
            ListGroup(stringResource(R.string.help_section_about)) {
                GroupItem(
                    headline = stringResource(R.string.help_version),
                    supporting = stringResource(R.string.help_version_value, version.first, version.second),
                    modifier = Modifier.testTag(TAG_VERSION).clickable {
                        when (val tap = unlock.tap()) {
                            is DeveloperUnlock.Tap.Left -> message(leftText(tap.taps))
                            DeveloperUnlock.Tap.NowOn -> {
                                update(developer.copy(unlocked = true))
                                message(nowOn)
                            }
                            DeveloperUnlock.Tap.AlreadyOn -> message(alreadyOn)
                        }
                    },
                )
                GroupItem(
                    headline = stringResource(R.string.help_source),
                    supporting = REPOSITORY_URL.removePrefix("https://"),
                    modifier = Modifier.clickable {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, REPOSITORY_URL.toUri()))
                        } catch (_: ActivityNotFoundException) {
                            message(noBrowser)
                        }
                    },
                )
            }
            if (developer.unlocked) {
                ListGroup(stringResource(R.string.help_section_developer)) {
                    GroupItem(
                        headline = stringResource(R.string.help_agent_control),
                        supporting = stringResource(R.string.help_agent_control_summary),
                        trailing = { Switch(checked = developer.agentControl, onCheckedChange = null) },
                        modifier = Modifier.testTag(TAG_AGENT_CONTROL).toggleable(
                            value = developer.agentControl,
                            role = Role.Switch,
                            onValueChange = { update(developer.copy(agentControl = it)) },
                        ),
                    )
                    GroupItem(
                        headline = stringResource(R.string.help_developer_hide),
                        supporting = stringResource(R.string.help_developer_hide_summary),
                        modifier = Modifier.clickable { update(DeveloperSettings()) },
                    )
                }
            }
        }
    }
}

/** An M3 list group: title, then the items on one rounded surface. */
@Composable
private fun ListGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = CameraSpacing.Md),
        )
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
        }
    }
}

@Composable
private fun GroupItem(
    headline: String,
    supporting: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = { Text(supporting) },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier,
    )
}

/** Test tags for the acceptance UI walk and adb (`uiautomator dump` resource ids). */
const val TAG_VERSION = "HELP_VERSION"
const val TAG_AGENT_CONTROL = "HELP_AGENT_CONTROL"
