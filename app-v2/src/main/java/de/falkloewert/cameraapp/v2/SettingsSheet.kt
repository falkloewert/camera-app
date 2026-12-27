package de.falkloewert.cameraapp.v2

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.camera.BubbleBorderColor
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.PhotoResolution
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.ui.components.HideStatusBarInDialog
import de.falkloewert.cameraapp.core.ui.components.LOCKED_ALPHA
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import kotlin.math.roundToInt

private val SheetSurface = Color(0xEB000000)
private val SheetIdle = Color(0xFF1F1F1F)
private val SheetInk = Color(0xFFE2E2E2)
private val SheetGrip = Color(0xFF919191)

/**
 * Settings sheet (docs/DESIGN-SYSTEM.md §6.6): title, the tabs „Allgemein | Pro“ where both have rows, and rows with
 * label and value on the left and round option buttons on the right. No scrim: the viewfinder stays bright behind it.
 * Rows carry the [ControlMap] names as test tags.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(
    settings: SettingsSheetState,
    viewModel: CameraViewModel,
    glyphAngle: State<Float>,
    onDismiss: () -> Unit,
    extra: @Composable () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = SheetSurface,
        scrimColor = Color.Transparent,
        dragHandle = { Box(Modifier.padding(top = CameraSpacing.Md, bottom = CameraSpacing.Sm).size(36.dp, 4.dp).background(SheetGrip, CircleShape)) },
    ) {
        HideStatusBarInDialog()
        // Every opening starts on „Allgemein“.
        var pro by remember { mutableStateOf(false) }
        val tabbed = settings.hasGeneral && settings.hasPro
        val showPro = settings.hasPro && (pro || !settings.hasGeneral)
        // The sheet is a window of its own, the resource ids of the screen do not reach it.
        Column(
            Modifier
                .semantics { testTagsAsResourceId = true }
                .verticalScroll(rememberScrollState())
                .padding(bottom = CameraSpacing.Md),
            verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
        ) {
            Text(
                stringResource(if (settings.video) R.string.settings_video else R.string.settings_photo),
                Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
                color = CameraChromeColors.primaryGlyph,
                style = MaterialTheme.typography.headlineSmall,
            )
            if (tabbed) {
                Row(Modifier.fillMaxWidth().padding(horizontal = CameraSpacing.Md), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Tab(R.string.tab_general, !showPro, "SETTINGS_TAB_GENERAL", Modifier.weight(1f)) { pro = false }
                    Tab(R.string.tab_pro, showPro, "SETTINGS_TAB_PRO", Modifier.weight(1f)) { pro = true }
                }
            }
            if (showPro) {
                settings.photoResolution?.let { PhotoResolutionRowView(it, glyphAngle, viewModel::setPhotoResolution) }
            } else {
                GeneralRows(settings, viewModel, glyphAngle)
                extra()
            }
        }
    }
}

@Composable
private fun Tab(@StringRes label: Int, selected: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(if (selected) 22.dp else 12.dp)
    Box(
        modifier.heightIn(min = 44.dp).clip(shape)
            .background(if (selected) CameraChromeColors.cameraAccent else SheetIdle)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(label),
            color = if (selected) CameraChromeColors.cameraOnAccent else SheetInk,
            style = MaterialTheme.typography.titleSmall,
        )
    }
}

@Composable
private fun GeneralRows(settings: SettingsSheetState, viewModel: CameraViewModel, glyphAngle: State<Float>) {
    settings.photoAspect?.let { row ->
        OptionRow(
            Control.PHOTO_ASPECT, stringResource(R.string.setting_photo_aspect), row,
            valueLabel = { "${it.long}:${it.short}" }, angle = glyphAngle, onSelect = viewModel::setPhotoAspect,
        ) { aspect, ink -> AspectGlyph(aspect, ink) }
    }
    settings.videoQuality?.let { row ->
        OptionRow(
            Control.VIDEO_QUALITY, stringResource(R.string.setting_video_quality), row,
            valueLabel = { it.label() }, angle = glyphAngle, onSelect = viewModel::setVideoQuality,
        ) { quality, ink -> GlyphText(quality.label(), ink) }
    }
    settings.bubbleLooks?.let { BubbleLooksRow(it, glyphAngle, viewModel::setBubbleLooks) }
    settings.bubbleBorder?.let { row ->
        val labels = mapOf(
            BubbleBorderColor.WHITE to stringResource(R.string.border_white),
            BubbleBorderColor.BLUE to stringResource(R.string.border_blue),
            BubbleBorderColor.GREEN to stringResource(R.string.border_green),
            BubbleBorderColor.VIOLET to stringResource(R.string.border_violet),
        )
        OptionRow(
            Control.BUBBLE_BORDER, stringResource(R.string.setting_bubble_border), row,
            valueLabel = { labels.getValue(it) }, angle = glyphAngle, onSelect = viewModel::setBubbleBorderColor,
        ) { color, ink ->
            // The ring keeps the white swatch visible on the white circle of the active button.
            Box(Modifier.size(20.dp).background(Color(color.argb), CircleShape).border(1.dp, ink.copy(alpha = 0.4f), CircleShape))
        }
    }
}

@Composable
private fun PhotoResolutionRowView(state: PhotoResolutionRow, angle: State<Float>, onSelect: (PhotoResolution) -> Unit) {
    val labels = state.megapixels.mapValues { stringResource(R.string.megapixels, it.value) }
    OptionRow(
        Control.PHOTO_RESOLUTION, stringResource(R.string.setting_video_quality), state.row,
        // Night takes its own size: the row stays in place and says why it does not act.
        valueLabel = { if (state.row.enabled) labels.getValue(it) else stringResource(R.string.resolution_night) },
        angle = angle, onSelect = onSelect,
        description = { labels.getValue(it) },
    ) { resolution, ink -> GlyphText("${state.megapixels.getValue(resolution)}\nMP", ink) }
}

/**
 * The looks the arrows of the bubble step through, one button each in its shape: ticked ones are in, the last tick
 * stays (the button does nothing then), so the arrows always have a look to show.
 */
@Composable
private fun BubbleLooksRow(row: MultiSettingRow<BubbleStyle>, angle: State<Float>, onChange: (Set<BubbleStyle>) -> Unit) {
    val labels = mapOf(
        BubbleStyle.CAPSULE to stringResource(R.string.look_capsule),
        BubbleStyle.CAPSULE_PLAIN to stringResource(R.string.look_capsule_plain),
        BubbleStyle.ROUNDED to stringResource(R.string.look_rounded),
        BubbleStyle.ROUNDED_PLAIN to stringResource(R.string.look_rounded_plain),
        BubbleStyle.SQUARE_PLAIN to stringResource(R.string.look_square),
    )
    SheetRow(
        Control.BUBBLE_LOOKS, stringResource(R.string.setting_bubble_looks),
        stringResource(R.string.count_of, row.selected.size, row.options.size),
    ) {
        row.options.forEach { look ->
            val ticked = look in row.selected
            val last = ticked && row.selected.size == 1
            OptionButton(
                ticked,
                Modifier.toggleable(ticked, enabled = !last, role = Role.Checkbox) {
                    onChange(if (ticked) row.selected - look else row.selected + look)
                }.semantics { contentDescription = labels.getValue(look) },
                angle,
            ) { ink -> LookGlyph(look, ink) }
        }
    }
}

/** Label and value on the left, [buttons] on the right. */
@Composable
private fun SheetRow(control: Control, label: String, value: String, buttons: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = CameraSpacing.Md).testTag(control.name),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = CameraSpacing.Sm)) {
            Text(label, color = SheetInk, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(value, color = CameraChromeColors.primaryGlyph, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp))
        }
        buttons()
    }
}

/** A [SheetRow] with one button per option, exactly one of them active. */
@Composable
private fun <T> OptionRow(
    control: Control,
    label: String,
    row: SettingRow<T>,
    valueLabel: @Composable (T) -> String,
    angle: State<Float>,
    onSelect: (T) -> Unit,
    description: (@Composable (T) -> String) = valueLabel,
    glyph: @Composable (T, Color) -> Unit,
) {
    SheetRow(control, label, valueLabel(row.selected)) {
        row.options.forEach { option ->
            val selected = option == row.selected
            val name = description(option)
            OptionButton(
                selected,
                Modifier.alpha(if (row.enabled) 1f else LOCKED_ALPHA)
                    .selectable(selected, enabled = row.enabled, role = Role.RadioButton) { onSelect(option) }
                    .semantics { contentDescription = name },
                angle,
            ) { ink -> glyph(option, ink) }
        }
    }
}

/** 40 dp in a 48 dp touch target: the active one a white circle, the others a dark rounded square. */
@Composable
private fun OptionButton(active: Boolean, modifier: Modifier, angle: State<Float>, glyph: @Composable (Color) -> Unit) {
    Box(modifier.size(CameraSpacing.MinTouchTarget), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(40.dp).background(
                if (active) CameraChromeColors.cameraAccent else SheetIdle,
                if (active) CircleShape else RoundedCornerShape(12.dp),
            ),
            contentAlignment = Alignment.Center,
        ) {
            // The button already says what it is, the glyph would only repeat it.
            Box(Modifier.graphicsLayer { rotationZ = angle.value }.clearAndSetSemantics {}) {
                glyph(if (active) CameraChromeColors.cameraOnAccent else SheetInk)
            }
        }
    }
}

@Composable
private fun GlyphText(text: String, ink: Color) {
    Text(text, color = ink, fontSize = 11.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
}

/** The frame itself, upright: 16:9 slim, 4:3 broader. */
@Composable
private fun AspectGlyph(aspect: PhotoAspect, ink: Color) {
    val height = 20.dp
    val width = height * (aspect.short.toFloat() / aspect.long)
    Box(Modifier.size(width, height).border(2.dp, ink, RoundedCornerShape(3.dp)))
}

/** The bubble in small: its rounding, and for a look with a border a ring around it. */
@Composable
private fun LookGlyph(look: BubbleStyle, ink: Color) {
    val shape = RoundedCornerShape(percent = (look.cornerRatio * 50).roundToInt())
    val width = if (look == BubbleStyle.SQUARE_PLAIN) 18.dp else 26.dp
    Box(
        Modifier.size(width, 18.dp)
            .then(if (look.border) Modifier.border(1.5.dp, ink, shape).padding(3.5.dp) else Modifier)
            .background(ink, shape),
    )
}

private fun VideoQuality.label(): String = when (this) {
    VideoQuality.SD -> "SD"
    VideoQuality.HD -> "HD"
    VideoQuality.FHD -> "FHD"
    VideoQuality.UHD -> "4K"
}
