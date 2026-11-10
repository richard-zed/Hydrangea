package com.richard.hydrangea

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.hypot

private val RingRadius = 48.dp
private val RingStroke = 2.5.dp

@Composable
fun RingOverlay(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val scheme =
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    val ringColor = scheme.primary

    val density = LocalDensity.current
    val radiusPx = with(density) { RingRadius.toPx() }
    val strokePx = with(density) { RingStroke.toPx() }

    val center = remember { Animatable(Offset.Unspecified, Offset.VectorConverter) }
    val scale = remember { Animatable(1f) }
    // Held in a local: AwaitPointerEventScope has no CoroutineScope receiver, so `launch`
    // does not resolve inside pointerInput.
    val uiScope = rememberCoroutineScope()

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(radiusPx) {
                // Home is derived from the canvas size, so it is known only after layout.
                val home = Offset(size.width / 2f, size.height * 0.62f)
                if (center.value == Offset.Unspecified) center.snapTo(home)

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val grab = hypot(
                        down.position.x - center.value.x,
                        down.position.y - center.value.y,
                    )

                    // A gesture starting outside the ring dismisses. One starting inside owns
                    // the ring until lift, even when the finger outruns it.
                    if (grab > radiusPx * scale.value * 1.6f) {
                        onDismiss()
                        return@awaitEachGesture
                    }

                    uiScope.launch { scale.animateTo(1.3f, spring(stiffness = Spring.StiffnessMedium)) }

                    // The chase must be CANCELLED per move, never awaited — animateTo suspends
                    // for the spring's full duration, so awaiting it would stall the pointer loop
                    // and the ring would only ever see one move event per gesture.
                    var chase: Job? = null
                    var pointer = down.id
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointer } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        if (change.positionChange() != Offset.Zero) {
                            chase?.cancel()
                            chase = uiScope.launch {
                                center.animateTo(
                                    targetValue = change.position,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessLow,
                                    ),
                                )
                            }
                        }
                        change.consume()
                    }
                    chase?.cancel()

                    // Every animateTo inside awaitEachGesture must be launched on uiScope;
                    // the pointer scope cannot invoke them directly.
                    uiScope.launch {
                        scale.animateTo(1f, spring(stiffness = Spring.StiffnessMedium))
                        center.animateTo(home, spring(stiffness = Spring.StiffnessLow))
                    }
                }
            },
    ) {
        // Scrim only: blurring the app behind is not possible for an overlay window.
        drawRect(color = Color.Black.copy(alpha = 0.42f))

        val c = center.value
        if (c != Offset.Unspecified) {
            drawCircle(
                color = ringColor,
                radius = radiusPx * scale.value,
                center = c,
                style = Stroke(width = strokePx),
            )
        }
    }
}
