package com.easternkite.grrdrivelog.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/**
 * Lays [content] out in the 1920×1080 reference frame the absolute HUD coordinates are authored in
 * and scales it uniformly to fit the available box.
 *
 * The twin-pod layout places its cards at exact reference pixels; without this wrapper the in-app
 * simulator's 1080×608 canvas would clip the right pod off-screen and the 64×36 renderer smoke test
 * would place every card outside its frame. The scale is `min(width / 1920, height / 1080)` so the
 * frame never stretches, and the whole frame stays anchored at the top-left corner.
 */
@Composable
public fun HudReferenceFrame(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = modifier) {
        val referenceWidth = OverlayHudDefaults.ReferenceFrameWidth
        val referenceHeight = OverlayHudDefaults.ReferenceFrameHeight
        val horizontal = maxWidth.value / referenceWidth.value
        val vertical = maxHeight.value / referenceHeight.value
        val scale = minOf(horizontal, vertical).takeIf { it.isFinite() && it > 0f } ?: 1f

        Box(
            modifier = Modifier
                .wrapContentSize(align = Alignment.TopStart, unbounded = true)
                .size(referenceWidth, referenceHeight)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(0f, 0f)
                },
        ) {
            content()
        }
    }
}

@Preview
@Composable
private fun HudReferenceFramePreview() {
    ProvideOverlayHudTheme {
        Box(
            modifier = Modifier
                .background(OverlayHudDefaults.PreviewBackdrop)
                .size(960.dp, 540.dp),
        ) {
            HudReferenceFrame(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val stroke = 4f
                            drawRect(
                                color = Color(0x3314FF8C),
                                topLeft = Offset(stroke, stroke),
                                size = androidx.compose.ui.geometry.Size(
                                    this.size.width - stroke * 2f,
                                    this.size.height - stroke * 2f,
                                ),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                            )
                        },
                )
            }
        }
    }
}
