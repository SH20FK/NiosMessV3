@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.core.designsystem

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

internal val LocalReducedMotion = androidx.compose.runtime.compositionLocalOf { false }

@Composable
internal fun observeReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun disabled() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    val reduced = remember(resolver) { mutableStateOf(disabled()) }
    androidx.compose.runtime.DisposableEffect(resolver) {
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { reduced.value = disabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced.value
}

@Composable
fun rememberReducedMotion(): Boolean = LocalReducedMotion.current

@Composable
fun Modifier.enterScreen(): Modifier {
    if (rememberReducedMotion()) return this
    val progress = remember { Animatable(0f) }
    val spatial = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(Unit) { progress.animateTo(1f, spatial) }
    return graphicsLayer {
        translationY = 24.dp.toPx() * (1f - progress.value)
        scaleX = 0.94f + 0.06f * progress.value
        scaleY = scaleX
    }
}

enum class NiosHaptic {
    Tick,
    Tap,
    Confirm,
    Reject,
    LongPress,
}

fun View.niosHaptic(kind: NiosHaptic) {
    val r = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val constant = when (kind) {
        NiosHaptic.Tick -> HapticFeedbackConstants.CLOCK_TICK
        NiosHaptic.Tap -> HapticFeedbackConstants.KEYBOARD_TAP
        NiosHaptic.LongPress -> HapticFeedbackConstants.LONG_PRESS
        NiosHaptic.Confirm -> if (r) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
        NiosHaptic.Reject -> if (r) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
    }
    performHapticFeedback(constant)
}

@Composable
fun rememberNiosHaptics(): (NiosHaptic) -> Unit {
    val view = LocalView.current
    return remember(view) { { kind -> view.niosHaptic(kind) } }
}

@Composable
fun Modifier.statePulse(key: Any?, squash: Float = 0.96f): Modifier {
    val scale = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val reduced = rememberReducedMotion()
    val first = remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        if (first.value) {
            first.value = false
            return@LaunchedEffect
        }
        if (reduced) return@LaunchedEffect
        scale.snapTo(squash)
        scale.animateTo(1f, spec)
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}


@Composable
fun DigitRoll(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    contentDescription: String = text,
) {
    val previous = remember { mutableStateOf(text) }
    val dir = remember(text) {
        val before = previous.value.filter(Char::isDigit).toLongOrNull() ?: 0L
        val after = text.filter(Char::isDigit).toLongOrNull() ?: 0L
        if (after < before) -1 else 1
    }
    androidx.compose.runtime.SideEffect { previous.value = text }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val reduced = rememberReducedMotion()
    Row(modifier.clearAndSetSemantics { this.contentDescription = contentDescription }) {
        text.forEachIndexed { index, char ->
            val fromRight = text.length - 1 - index
            key(fromRight) {
                AnimatedContent(
                    targetState = char,
                    transitionSpec = {
                        val transform = if (reduced) {
                            fadeIn(effects) togetherWith fadeOut(effects)
                        } else {
                            (slideInVertically(spatial) { h -> h * dir } + fadeIn(effects)) togetherWith
                                (slideOutVertically(spatial) { h -> -h * dir } +
                                    fadeOut(effects))
                        }
                        transform using SizeTransform(clip = true)
                    },
                    label = "digitRoll",
                ) { c ->
                    Text(c.toString(), style = style, color = color)
                }
            }
        }
    }
}
