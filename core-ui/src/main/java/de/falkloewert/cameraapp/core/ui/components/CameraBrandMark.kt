package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.R
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme

/**
 * Adaptive-icon mask ratio (108 dp full layer / 72 dp safe viewport = 1.5x) so the brand mark
 * renders with the same visual proportion inside a circular or squircle container as on Android
 * launchers (`docs/DESIGN-SYSTEM.md` §4 / Issue #16).
 */
private const val ADAPTIVE_ICON_MASK_SCALE = 108f / 72f

/**
 * Reusable minimalist sage-green-on-dark 6-blade aperture brand emblem (`docs/DESIGN-SYSTEM.md` §4,
 * Issue #16) backed by `ic_camera_brand_background` and `ic_camera_brand_foreground`.
 */
@Composable
fun CameraBrandMark(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    contentDescription: String? = stringResource(R.string.core_ui_brand_mark_description),
    showBackground: Boolean = true,
    shape: Shape = CircleShape,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(shape),
        contentAlignment = Alignment.Center,
    ) {
        if (showBackground) {
            Image(
                painter = painterResource(id = R.drawable.ic_camera_brand_background),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = ADAPTIVE_ICON_MASK_SCALE,
                        scaleY = ADAPTIVE_ICON_MASK_SCALE,
                    ),
            )
        }
        Image(
            painter = painterResource(id = R.drawable.ic_camera_brand_foreground),
            contentDescription = contentDescription,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = ADAPTIVE_ICON_MASK_SCALE,
                    scaleY = ADAPTIVE_ICON_MASK_SCALE,
                ),
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun CameraBrandMarkPreview() {
    CameraAppTheme {
        CameraBrandMark(size = 72.dp)
    }
}
