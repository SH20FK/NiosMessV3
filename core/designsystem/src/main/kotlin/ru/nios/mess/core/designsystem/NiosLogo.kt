package ru.nios.mess.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * Vector mark faithfully redrawn from the supplied NiosMess pebble-bubble logo:
 * an organic rounded speech-bubble contour with a bottom-right tail and the
 * stepped geometric "N" glyph centered inside.
 */
@Composable
fun NiosLogoMark(
    modifier: Modifier = Modifier.size(40.dp),
    tint: Color = LocalContentColor.current,
    filledBackground: Color? = null,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sx = w / 100f
        val sy = h / 100f
        val strokeWidth = (w * 0.058f).coerceAtLeast(1.8f)

        val bubblePath = Path().apply {
            moveTo(48f * sx, 16f * sy)
            cubicTo(69f * sx, 15f * sy, 84f * sx, 28f * sy, 84f * sx, 49f * sy)
            cubicTo(84f * sx, 68f * sy, 73f * sx, 79f * sy, 56f * sx, 81f * sy)
            cubicTo(52f * sx, 81.5f * sy, 50f * sx, 85f * sy, 48f * sx, 87f * sy)
            cubicTo(45f * sx, 87f * sy, 43f * sx, 82f * sy, 41f * sx, 79f * sy)
            cubicTo(24f * sx, 75f * sy, 15f * sx, 63f * sy, 17f * sx, 45f * sy)
            cubicTo(19f * sx, 27f * sy, 31f * sx, 17f * sy, 48f * sx, 16f * sy)
            close()
        }

        if (filledBackground != null) {
            drawPath(path = bubblePath, color = filledBackground)
        }

        drawPath(
            path = bubblePath,
            color = tint,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        val glyphPath = Path().apply {
            moveTo(31f * sx, 56f * sy)
            lineTo(37.5f * sx, 56f * sy)
            lineTo(44.5f * sx, 38f * sy)
            lineTo(56.5f * sx, 58f * sy)
            lineTo(63f * sx, 42f * sy)
            lineTo(70f * sx, 42f * sy)
        }

        drawPath(
            path = glyphPath,
            color = tint,
            style = Stroke(
                width = (strokeWidth * 1.05f),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}
