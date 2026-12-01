package com.myapp.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.myapp.app.data.AppSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Soft ease-out (fast start, long gentle landing): the same curve the bars and the unlock reveal use. */
val EntranceEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/** Process-wide: has the app finished its busy start-up (splash gone, first frames calm)? */
object UiSettleState {
    var settled by mutableStateOf(false)

    /**
     * true while the Home intro (unlock reveal + the chart growing up) is playing. Background work (warming up the
     * other tabs, alarm registration) waits for it to be false, so nothing steals frames from the animation.
     */
    var introBusy by mutableStateOf(false)
}

/** Suspends until the Home intro animation is over (returns at once when it is not playing). */
suspend fun awaitIntroIdle() {
    if (!UiSettleState.introBusy) return
    androidx.compose.runtime.snapshotFlow { UiSettleState.introBusy }.first { !it }
    delay(120)   // let the last frame of the animation land first
}

/** Suspends while any lock screen (PIN / pattern / fingerprint) is up, then a little longer so its fade-out is over. */
suspend fun awaitLockGone() {
    val up = {
        com.myapp.app.ui.popup.LockState.pinVisible || com.myapp.app.ui.popup.LockState.patternVisible ||
            com.myapp.app.ui.popup.LockState.biometricVisible
    }
    if (!up()) return
    androidx.compose.runtime.snapshotFlow { up() }.first { !it }
    delay(com.myapp.app.ui.popup.LOCK_EXIT_MS.toLong() + 60L)
}

/** Waits until the main thread is idle: the splash is gone AND a few frames in a row come on time. */
private suspend fun awaitCalmFrames() {
    while (!AppSession.uiReady) withFrameNanos { }
    val start = withFrameNanos { it }
    var last = start
    var calm = 0
    // 4 on-time frames in a row (< 24 ms apart, so also fine at 90 / 120 Hz); never wait longer than 1 s
    while (calm < 4 && last - start < 1_000_000_000L && !UiSettleState.settled) {
        val now = withFrameNanos { it }
        if (now - last < 24_000_000L) calm++ else calm = 0
        last = now
    }
    delay(50)
}

/**
 * false while the app is still starting (native splash on screen, first frames busy), true once it is calm.
 * Screens that animate in at launch (lock screen, Welcome screen) wait for this, so their entrance starts on a
 * quiet main thread and is smooth instead of stuttering through the start-up work. After start-up it is true at once.
 */
@Composable
fun rememberUiSettled(): Boolean {
    LaunchedEffect(Unit) {
        if (!UiSettleState.settled) {
            awaitCalmFrames()
            UiSettleState.settled = true
        }
    }
    return UiSettleState.settled
}

/**
 * Fade + gentle rise into place. Animates (once) after [go] turns true and [delayMs] have passed, so several
 * parts of one screen can come in one after another. Runs in the graphics layer (no recomposition per frame).
 */
@Composable
fun Modifier.entrance(
    go: Boolean,
    delayMs: Int = 0,
    rise: Dp = 22.dp,
    durationMs: Int = 560,
    scaleFrom: Float = 1f,
): Modifier {
    val p = remember { Animatable(0f) }
    LaunchedEffect(go) {
        if (go) {
            delay(delayMs.toLong())
            p.animateTo(1f, tween(durationMs, easing = EntranceEase))
        }
    }
    val risePx = with(LocalDensity.current) { rise.toPx() }
    return this.graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * risePx
        if (scaleFrom != 1f) {
            val sc = scaleFrom + (1f - scaleFrom) * p.value
            scaleX = sc
            scaleY = sc
        }
    }
}

/**
 * Like [entrance] but REPLAYS every time [open] turns true (for content that stays composed while hidden, e.g. the Home
 * funds panel): fade + gentle rise, starting [delayMs] after the panel begins to open. When it closes it is reset
 * after the panel has gone, ready for the next opening.
 */
@Composable
fun Modifier.replayEntrance(
    open: Boolean,
    delayMs: Int = 0,
    rise: Dp = 14.dp,
    durationMs: Int = 420,
): Modifier {
    val p = remember { Animatable(0f) }
    LaunchedEffect(open) {
        if (open) {
            p.snapTo(0f)
            delay(delayMs.toLong())
            p.animateTo(1f, tween(durationMs, easing = EntranceEase))
        } else {
            delay(360)   // the panel is still shrinking: keep the content as it is until it is gone
            p.snapTo(0f)
        }
    }
    val risePx = with(LocalDensity.current) { rise.toPx() }
    return this.graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * risePx
    }
}

/**
 * Fade + rise + settle driven by ONE shared clock ([clock], 0..1) instead of a timer of its own: the item plays its
 * motion while the clock moves from [start] to [end]. Several items with different windows therefore come in one after
 * another AND all finish together with the clock (no late pop-in after the container stopped growing). Read only in the
 * graphics layer, so nothing recomposes while it runs; closing simply plays the same motion backwards.
 */
@Composable
fun Modifier.staggeredReveal(
    clock: State<Float>,
    start: Float,
    end: Float,
    rise: Dp = 14.dp,
    scaleFrom: Float = 1f,
): Modifier {
    val risePx = with(LocalDensity.current) { rise.toPx() }
    val span = (end - start).coerceAtLeast(0.001f)
    return this.graphicsLayer {
        val p = EntranceEase.transform(((clock.value - start) / span).coerceIn(0f, 1f))
        alpha = p
        translationY = (1f - p) * risePx
        if (scaleFrom != 1f) {
            val sc = scaleFrom + (1f - scaleFrom) * p
            scaleX = sc
            scaleY = sc
        }
    }
}
