package ru.nios.mess

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.ViewConfiguration
import android.view.Window
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.nios.mess.core.designsystem.rememberReducedMotion

/** Leave gestures usable, but suspend decorative work in the background and in Battery Saver. */
@Composable
internal fun rememberMotionAllowed(): Boolean {
    val context = LocalContext.current
    var allowed by remember(context) { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        val power = context.getSystemService(PowerManager::class.java)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                allowed = power?.isPowerSaveMode != true
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        allowed = power?.isPowerSaveMode != true
        onPauseOrDispose {
            context.unregisterReceiver(receiver)
            allowed = false
        }
    }
    return allowed
}

@Composable
internal fun Modifier.adaptiveScrollRefresh(window: Window, allowed: Boolean): Modifier {
    // Android 15+ touch boost and Compose's native frame rate votes handle ARR.
    // Before Android 12 there is no way to enumerate seamless alternatives.
    if (Build.VERSION.SDK_INT < 31 || Build.VERSION.SDK_INT >= 35 || !allowed || rememberReducedMotion()) return this
    val scope = rememberCoroutineScope()
    val boost = remember(window, scope) { ScrollBoost(window, scope) }
    LifecycleResumeEffect(boost) {
        onPauseOrDispose { boost.stop() }
    }
    return nestedScroll(boost)
}

/** One non-consuming observer for scroll and fling events in the whole activity. */
@RequiresApi(31)
private class ScrollBoost(private val window: Window, private val scope: CoroutineScope) : NestedScrollConnection {
    private var release: Job? = null
    private var until = 0L
    private var requested = 0f

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed == Offset.Zero) return Offset.Zero
        until = SystemClock.uptimeMillis() + ViewConfiguration.getScrollDefaultDelay()
        if (release == null) {
            val mode = window.decorView.display?.mode ?: return Offset.Zero
            val highest = mode.alternativeRefreshRates.maxOrNull()
            val params = window.attributes
            if (highest != null && params.preferredDisplayModeId == 0 && params.preferredRefreshRate == 0f) {
                val rate = maxOf(mode.refreshRate, highest)
                if (rate > 60.5f) {
                    requested = rate
                    params.preferredRefreshRate = rate
                    window.attributes = params
                }
            }
            // Even a 60 Hz device only needs one mode lookup per gesture.
            release = scope.launch {
                while (true) {
                    val remaining = until - SystemClock.uptimeMillis()
                    if (remaining <= 0L) break
                    delay(remaining)
                }
                restore()
            }
        }
        return Offset.Zero
    }

    fun stop() {
        release?.cancel()
        restore()
    }

    private fun restore() {
        val params = window.attributes
        if (requested != 0f && params.preferredRefreshRate == requested) {
            params.preferredRefreshRate = 0f
            window.attributes = params
        }
        requested = 0f
        release = null
    }
}
