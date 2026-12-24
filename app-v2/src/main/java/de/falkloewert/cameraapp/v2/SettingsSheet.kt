package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import de.falkloewert.cameraapp.core.camera.BubbleBorderColor
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.ui.components.HideStatusBarInDialog
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing

/**
 * Settings sheet (docs/DESIGN-SYSTEM.md §6.6) with M3 standard parts only, the look comes later with the
 * design language. No scrim: the viewfinder stays bright behind it. Rows carry the [ControlMap] names as test tags.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(settings: SettingsSheetState, viewModel: CameraViewModel, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent,
    ) {
        HideStatusBarInDialog()
        // The sheet is a window of its own, the resource ids of the screen do not reach it.
        Column(
            Modifier
                .semantics { testTagsAsResourceId = true }
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CameraSpacing.Lg)
                .padding(bottom = CameraSpacing.Lg),
            verticalArrangement = Arrangement.spacedBy(CameraSpacing.Md),
        ) {
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleLarge)
            settings.photoAspect?.let { row ->
                SettingRowView(Control.PHOTO_ASPECT, stringResource(R.string.setting_photo_aspect), row, { "${it.long}:${it.short}" }, viewModel::setPhotoAspect)
            }
            settings.videoQuality?.let { row ->
                SettingRowView(Control.VIDEO_QUALITY, stringResource(R.string.setting_video_quality), row, { it.label() }, viewModel::setVideoQuality)
            }
            settings.bubbleLooks?.let { row -> BubbleLooksRow(row, viewModel::setBubbleLooks) }
            settings.bubbleBorder?.let { row ->
                val labels = mapOf(
                    BubbleBorderColor.WHITE to stringResource(R.string.border_white),
                    BubbleBorderColor.BLUE to stringResource(R.string.border_blue),
                    BubbleBorderColor.GREEN to stringResource(R.string.border_green),
                    BubbleBorderColor.VIOLET to stringResource(R.string.border_violet),
                )
                SettingRowView(Control.BUBBLE_BORDER, stringResource(R.string.setting_bubble_border), row, { labels.getValue(it) }, viewModel::setBubbleBorderColor)
            }
        }
    }
}

/**
 * The looks the arrows of the bubble step through, one chip each: ticked ones are in, the last tick stays (the chip
 * is disabled then), so the arrows always have a look to show.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BubbleLooksRow(row: MultiSettingRow<BubbleStyle>, onChange: (Set<BubbleStyle>) -> Unit) {
    val labels = mapOf(
        BubbleStyle.CAPSULE to stringResource(R.string.look_capsule),
        BubbleStyle.CAPSULE_PLAIN to stringResource(R.string.look_capsule_plain),
        BubbleStyle.ROUNDED to stringResource(R.string.look_rounded),
        BubbleStyle.ROUNDED_PLAIN to stringResource(R.string.look_rounded_plain),
        BubbleStyle.SQUARE_PLAIN to stringResource(R.string.look_square),
    )
    Column(Modifier.fillMaxWidth().testTag(Control.BUBBLE_LOOKS.name), verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
        Text(stringResource(R.string.setting_bubble_looks), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
            row.options.forEach { look ->
                val ticked = look in row.selected
                FilterChip(
                    selected = ticked,
                    onClick = { onChange(if (ticked) row.selected - look else row.selected + look) },
                    label = { Text(labels.getValue(look), maxLines = 1) },
                    enabled = !(ticked && row.selected.size == 1),
                    leadingIcon = if (ticked) {
                        { Icon(painter = painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/** Label and one segmented button per option. */
@Composable
private fun <T> SettingRowView(
    control: Control,
    label: String,
    row: SettingRow<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag(control.name), verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            row.options.forEachIndexed { index, option ->
                val selected = option == row.selected
                SegmentedButton(
                    selected = selected,
                    onClick = { onSelect(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, row.options.size),
                    enabled = row.enabled,
                ) { Text(optionLabel(option), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

private fun VideoQuality.label(): String = when (this) {
    VideoQuality.SD -> "SD"
    VideoQuality.HD -> "HD"
    VideoQuality.FHD -> "FHD"
    VideoQuality.UHD -> "4K"
}
