package de.falkloewert.cameraapp.v2

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** The public repository; the app is open source (#138). */
private const val REPOSITORY_URL = "https://github.com/falkloewert/camera-app"
private const val RELEASES_URL = "$REPOSITORY_URL/releases"

/** Lines the Protokoll dialog shows; the whole 7 days go out through „Teilen“. */
private const val LOG_LINES = 300

/**
 * Info & Hilfe (#138) behind the „?“ over the viewfinder: general things, the camera settings stay behind the gear.
 * M3 list groups in the neutral scheme. Seven taps on „Version“ unlock the developer area with the agent control
 * (#151, docs/agent-steuerung.md). [mode] goes into a bug report; opening the page checks for an update.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpScreen(
    developerStore: DeveloperStore,
    services: HelpServices,
    mode: ScreenMode,
    onBack: () -> Unit,
) {
    val (appLog, reports, update) = services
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
    fun setDeveloper(next: DeveloperSettings) {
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
    val saved = stringResource(R.string.help_report_saved)
    val reportTitle = stringResource(R.string.help_report_share_title)
    val logTitle = stringResource(R.string.help_log_share_title)
    val logEmpty = stringResource(R.string.help_log_empty)

    val updateStatus by update.status.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { if (updateStatus == UpdateStatus.Unknown) update.check() }
    var savedReports by remember { mutableStateOf(reports.list()) }
    var dialog by remember { mutableStateOf<HelpDialog?>(null) }

    fun openUrl(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            message(noBrowser)
        }
    }

    fun newReport(text: String) = BugReport(
        at = Instant.now(),
        text = text,
        version = "${version.first} (${version.second})",
        device = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
        mode = mode.name,
    ).also {
        reports.save(it)
        // The marker in the Protokoll: the report's lines are found by searching for it.
        Log.i(REPORT_TAG, it.text)
        savedReports = reports.list()
    }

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
            ListGroup(stringResource(R.string.help_section_help)) {
                GroupItem(
                    headline = stringResource(R.string.help_modes),
                    supporting = stringResource(R.string.help_modes_summary),
                    modifier = Modifier.clickable { dialog = HelpDialog.Info(R.string.help_modes, R.string.help_modes_text) },
                )
                GroupItem(
                    headline = stringResource(R.string.help_report),
                    supporting = stringResource(R.string.help_report_summary),
                    modifier = Modifier.testTag(TAG_REPORT).clickable { dialog = HelpDialog.NewReport },
                )
                if (savedReports.isNotEmpty()) {
                    GroupItem(
                        headline = stringResource(R.string.help_reports),
                        supporting = resources.getQuantityString(R.plurals.help_reports_count, savedReports.size, savedReports.size),
                        modifier = Modifier.clickable { dialog = HelpDialog.Reports },
                    )
                }
                GroupItem(
                    headline = stringResource(R.string.help_log),
                    supporting = stringResource(R.string.help_log_summary),
                    modifier = Modifier.testTag(TAG_LOG).clickable {
                        scope.launch {
                            val lines = withContext(Dispatchers.IO) { appLog.tail(LOG_LINES) }
                            if (lines.isEmpty()) message(logEmpty) else dialog = HelpDialog.LogLines(lines)
                        }
                    },
                )
            }
            ListGroup(stringResource(R.string.help_section_about)) {
                GroupItem(
                    headline = stringResource(R.string.help_version),
                    supporting = stringResource(R.string.help_version_value, version.first, version.second),
                    modifier = Modifier.testTag(TAG_VERSION).clickable {
                        when (val tap = unlock.tap()) {
                            is DeveloperUnlock.Tap.Left -> message(leftText(tap.taps))
                            DeveloperUnlock.Tap.NowOn -> {
                                setDeveloper(developer.copy(unlocked = true))
                                message(nowOn)
                            }
                            DeveloperUnlock.Tap.AlreadyOn -> message(alreadyOn)
                        }
                    },
                )
                GroupItem(
                    headline = stringResource(R.string.help_update),
                    supporting = updateText(updateStatus),
                    trailing = if (updateStatus is UpdateStatus.Available) ({ Badge() }) else null,
                    modifier = Modifier.testTag(TAG_UPDATE).clickable {
                        when (val status = updateStatus) {
                            is UpdateStatus.Available -> update.install(status.release)
                            is UpdateStatus.Failed -> status.release?.let(update::install) ?: update.check()
                            UpdateStatus.Unknown, UpdateStatus.Current -> update.check()
                            UpdateStatus.Checking, is UpdateStatus.Downloading -> Unit
                        }
                    },
                )
                GroupItem(
                    headline = stringResource(R.string.help_news),
                    supporting = stringResource(R.string.help_news_summary),
                    modifier = Modifier.clickable { openUrl(RELEASES_URL) },
                )
                GroupItem(
                    headline = stringResource(R.string.help_privacy),
                    supporting = stringResource(R.string.help_privacy_summary),
                    modifier = Modifier.clickable { dialog = HelpDialog.Info(R.string.help_privacy, R.string.help_privacy_text) },
                )
                GroupItem(
                    headline = stringResource(R.string.help_licenses),
                    supporting = stringResource(R.string.help_licenses_summary),
                    modifier = Modifier.clickable { dialog = HelpDialog.Info(R.string.help_licenses, R.string.help_licenses_text) },
                )
                GroupItem(
                    headline = stringResource(R.string.help_source),
                    supporting = REPOSITORY_URL.removePrefix("https://"),
                    modifier = Modifier.clickable { openUrl(REPOSITORY_URL) },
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
                            onValueChange = { setDeveloper(developer.copy(agentControl = it)) },
                        ),
                    )
                    GroupItem(
                        headline = stringResource(R.string.help_developer_hide),
                        supporting = stringResource(R.string.help_developer_hide_summary),
                        modifier = Modifier.clickable { setDeveloper(DeveloperSettings()) },
                    )
                }
            }
        }
    }

    when (val open = dialog) {
        null -> Unit
        is HelpDialog.Info -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(open.title)) },
            text = { Text(stringResource(open.text), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.help_close)) } },
        )
        is HelpDialog.LogLines -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.help_log)) },
            text = {
                // Newest at the bottom, like logcat; opens scrolled there.
                val scroll = rememberScrollState()
                LaunchedEffect(Unit) { scroll.scrollTo(scroll.maxValue) }
                Text(
                    open.lines.joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.verticalScroll(scroll).horizontalScroll(rememberScrollState()),
                    softWrap = false,
                )
            },
            confirmButton = {
                TextButton(onClick = { scope.launch { shareLog(context, appLog, logTitle) } }) {
                    Text(stringResource(R.string.help_report_share))
                }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.help_close)) } },
        )
        HelpDialog.NewReport -> NewReportDialog(
            onSave = { text, share ->
                val report = newReport(text)
                dialog = null
                if (share) scope.launch { shareReport(context, report, appLog, reportTitle) } else message(saved)
            },
            onDismiss = { dialog = null },
        )
        HelpDialog.Reports -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.help_reports)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    savedReports.forEach { report ->
                        ListItem(
                            headlineContent = { Text(report.text.lineSequence().first(), maxLines = 2) },
                            supportingContent = { Text(report.whenText()) },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                            modifier = Modifier.clickable { dialog = HelpDialog.Report(report) },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.help_close)) } },
        )
        is HelpDialog.Report -> AlertDialog(
            onDismissRequest = { dialog = HelpDialog.Reports },
            title = { Text(open.report.whenText()) },
            text = { Text(open.report.toText(), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { scope.launch { shareReport(context, open.report, appLog, reportTitle) } }) {
                    Text(stringResource(R.string.help_report_share))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    reports.delete(open.report)
                    savedReports = reports.list()
                    dialog = if (savedReports.isEmpty()) null else HelpDialog.Reports
                }) { Text(stringResource(R.string.help_report_delete)) }
            },
        )
    }
}

/** What Info & Hilfe works with besides the developer settings; one set per activity. */
data class HelpServices(val log: AppLog, val reports: BugReportStore, val update: UpdateModel)

/** The dialogs of Info & Hilfe; one at a time. */
private sealed interface HelpDialog {
    data class Info(@param:StringRes val title: Int, @param:StringRes val text: Int) : HelpDialog
    data class LogLines(val lines: List<String>) : HelpDialog
    data object NewReport : HelpDialog
    data object Reports : HelpDialog
    data class Report(val report: BugReport) : HelpDialog
}

@Composable
private fun updateText(status: UpdateStatus): String = when (status) {
    UpdateStatus.Unknown -> stringResource(R.string.help_update_unknown)
    UpdateStatus.Checking -> stringResource(R.string.help_update_checking)
    UpdateStatus.Current -> stringResource(R.string.help_update_current)
    is UpdateStatus.Available -> stringResource(R.string.help_update_available, status.release.version)
    is UpdateStatus.Downloading -> stringResource(R.string.help_update_downloading, (status.progress * 100).roundToInt())
    is UpdateStatus.Failed -> stringResource(
        if (status.release == null) R.string.help_update_no_connection else R.string.help_update_download_failed,
    )
}

@Composable
private fun NewReportDialog(onSave: (String, share: Boolean) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    // Two fast taps would save two reports before the dialog is gone.
    var sent by remember { mutableStateOf(false) }
    fun send(share: Boolean) {
        if (sent) return
        sent = true
        onSave(text, share)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.help_report)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(stringResource(R.string.help_report_hint)) },
                minLines = 3,
                modifier = Modifier.fillMaxWidth().testTag(TAG_REPORT_TEXT),
            )
        },
        confirmButton = {
            TextButton(onClick = { send(share = true) }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.help_report_share))
            }
        },
        dismissButton = {
            TextButton(onClick = { send(share = false) }, enabled = text.isNotBlank(), modifier = Modifier.testTag(TAG_REPORT_SAVE)) {
                Text(stringResource(R.string.help_report_save))
            }
        },
    )
}

private val REPORT_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

private fun BugReport.whenText(): String = REPORT_TIME.format(at.atZone(ZoneId.systemDefault()))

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
const val TAG_REPORT = "HELP_REPORT"
const val TAG_REPORT_TEXT = "HELP_REPORT_TEXT"
const val TAG_REPORT_SAVE = "HELP_REPORT_SAVE"
const val TAG_UPDATE = "HELP_UPDATE"
const val TAG_LOG = "HELP_LOG"

/** logcat tag of a bug report's marker line in the Protokoll. */
const val REPORT_TAG = "Fehlermeldung"
