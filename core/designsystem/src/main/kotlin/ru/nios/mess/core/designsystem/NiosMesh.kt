package ru.nios.mess.core.designsystem

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal val LocalMeshMotion = compositionLocalOf { true }

private const val LOOP_NANOS = 24_000_000_000L
private const val RADIANS_PER_LOOP = 6.283185307179586f

@Composable
fun meshClock(): State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    if (LocalMeshMotion.current && !rememberReducedMotion()) {
        LaunchedEffect(phase) {
            // Only the ambient artwork runs at ~30 fps. Sample the display's frame
            // clock after sleeping so the UI can still scroll at 90/120 Hz or higher.
            val initial = phase.floatValue
            val start = withFrameNanos { it }
            while (isActive) {
                delay(27L)
                withFrameNanos { frame ->
                    val elapsed = (frame - start) % LOOP_NANOS
                    phase.floatValue = (initial + elapsed * RADIANS_PER_LOOP / LOOP_NANOS) % RADIANS_PER_LOOP
                }
            }
        }
    }
    return phase
}

/** Shared fluid background for chat, profile and the palette picker. Bubbles stay opaque. */
@Composable
fun NiosMesh(
    palette: Palette,
    modifier: Modifier,
    colors: ColorScheme = MaterialTheme.colorScheme,
    phase: State<Float>? = null,
    wallpaper: Boolean = false,
) {
    val ink = if (palette == Palette.WALLPAPER) colors.primary else palette.ink
    val glow = if (palette == Palette.WALLPAPER) colors.tertiary else palette.glow
    val dark = colors.surface.luminance() < .4f
    val base = colors.surface
    if (wallpaper && base == Color.Black) return
    val clock = phase ?: meshClock()
    val stops = remember(ink, glow, base, dark, wallpaper) {
        if (wallpaper) {
            val depth = if (dark) .32f else .26f
            listOf(lerp(base, ink, depth), base, lerp(base, glow, depth * .78f),
                lerp(base, ink, depth * .27f))
        } else listOf(lerp(ink, Color.Black, .32f), ink, glow, lerp(ink, Color.White, .46f))
    }
    // Keep shader objects alive during resizes and isolate redraws from the scrolling UI.
    val gpu = remember(stops) {
        if (Build.VERSION.SDK_INT >= 33) runCatching { fluidShader(stops) }.getOrNull() else null
    }
    Box(modifier.graphicsLayer { clip = true }.drawWithCache {
        val w = size.width
        val h = size.height
        val shader = gpu?.invoke(w.coerceAtLeast(1f), h.coerceAtLeast(1f))
        var fallback: MeshPaint? = null
        val fold = Path()
        val hairline = Stroke(.9.dp.toPx())
        val light = if (wallpaper && dark) stops[0] else Color.White
        val veil = Brush.verticalGradient(listOf(
            Color.Transparent, light.copy(alpha = if (wallpaper) .12f else .24f),
            stops[2].copy(alpha = .04f), Color.Transparent,
        ))
        val sheen = Brush.horizontalGradient(listOf(Color.Transparent,
            light.copy(alpha = if (wallpaper) .26f else .55f), Color.Transparent))
        val tint = if (wallpaper && dark) .6f else 1f
        onDrawBehind {
            val paint = if (shader != null && drawContext.canvas.nativeCanvas.isHardwareAccelerated) shader
                else fallback ?: softMesh(stops, w, h).also { fallback = it }
            val t = clock.value + palette.ordinal * .64f
            paint(t)
            // Widening folds reveal the motion even on a narrow, low-contrast surface.
            val x = .22f * cos(t)
            val y = .23f * sin(t)
            repeat(3) { i ->
                val k = i * .12f
                fold.rewind()
                fold.moveTo(-2f, h * (.55f + y + k))
                fold.cubicTo(w * (.25f + x), h * (1.55f - k * 1.8f - y),
                    w * (.60f + x), h * (-.55f + k * 1.6f - y), w + 2f, h * (.27f + y + k))
                drawPath(fold, sheen, alpha = tint / (i + 1), style = hairline)
                fold.lineTo(w + 2f, h)
                fold.lineTo(-2f, h)
                fold.close()
                drawPath(fold, veil, alpha = tint / (i + 1))
            }
        }
    })
}

private typealias MeshPaint = DrawScope.(Float) -> Unit

// Android 9–12. Cached gradient brushes orbit in the same 24-second cycle.
private fun softMesh(stops: List<Color>, w: Float, h: Float): MeshPaint {
    val r = maxOf(w, h, 1f) * .79f
    val brushes = stops.map { color -> Brush.radialGradient(
        listOf(color, color.copy(alpha = 0f)), center = Offset.Zero, radius = r,
    ) }
    return { t ->
        drawRect(stops[1])
        fun spot(i: Int, x: Float, y: Float) {
            translate(w * x, h * y) { drawCircle(brushes[i], r, center = Offset.Zero) }
        }
        spot(0, .14f + .24f * sin(t), .17f + .21f * cos(t * 2))
        spot(3, .50f + .31f * cos(t), .70f + .25f * sin(t * 2))
        spot(2, .78f + .23f * cos(t * 2), .38f + .35f * sin(t))
    }
}

// AGSL adaptation of NiosMess Flutter's ethereal_mesh.frag. Animate four poles and
// warp their field with periodic waves. No per-pixel noise octaves on mobile.
@RequiresApi(33)
private fun fluidShader(stops: List<Color>): (Float, Float) -> MeshPaint {
    val shader = RuntimeShader(FLOW)
    stops.forEachIndexed { index, color -> shader.setColorUniform("c$index", color.toArgb()) }
    val brush = ShaderBrush(shader)
    return { w, h ->
        shader.setFloatUniform("bounds", w, h)
        val paint: MeshPaint = { t ->
            // The four poles depend only on time. Compute once per draw, not per pixel.
            val sinT = sin(t)
            val sin2T = sin(2 * t)
            val cos2T = cos(2 * t)
            shader.setFloatUniform("ab", -.74f + .42f * cos(t), -.55f + .32f * sin2T,
                -.18f + .48f * sinT, .72f + .22f * cos2T)
            shader.setFloatUniform("cd", .73f + .31f * cos2T, -.08f + .55f * sinT,
                .05f + .41f * cos(t + 1.6f), -.37f + .4f * sin(2 * t + 1.5f))
            shader.setFloatUniform("phase", t)
            drawRect(brush)
        }
        paint
    }
}

private const val FLOW = """
uniform float2 bounds;
uniform float phase;
uniform float4 ab;
uniform float4 cd;
layout(color) uniform half4 c0;
layout(color) uniform half4 c1;
layout(color) uniform half4 c2;
layout(color) uniform half4 c3;

float falloff(float2 p) {
    float a = 0.16 + dot(p,p);
    return 1.0 / (a * a);
}
half4 main(float2 pixel) {
    float t = phase;
    float2 p = (pixel / bounds - 0.5) * 2.0;
    float2 flow = float2(sin(2.4*p.y + t + sin(2.1*p.x - t)),
                         cos(2.5*p.x - t + cos(2.3*p.y + t)));
    p += 0.32 * flow + 0.11 * sin(4.0 * flow.yx + 2.0 * t);
    float a = falloff(p - ab.xy);
    float b = falloff(p - ab.zw);
    float c = falloff(p - cd.xy);
    float d = falloff(p - cd.zw);
    float3 col = (a*c0.rgb + b*c1.rgb + c*c2.rgb + d*c3.rgb) / (a+b+c+d);
    float noise = fract(52.982 * fract(dot(pixel, float2(0.06711,0.00584))));
    return half4(clamp(col + (noise - 0.5) / 255.0, 0.0, 1.0), 1.0);
}
"""
