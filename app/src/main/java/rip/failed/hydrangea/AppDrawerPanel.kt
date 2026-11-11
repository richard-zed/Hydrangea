package rip.failed.hydrangea

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AppDrawerPanel(
    // A lambda, not a Float: the slide drives one translationY inside graphicsLayer, but a
    // value parameter made every animation frame recompose the whole grid and all its
    // tiles. Reading it inside the layer block skips recomposition entirely.
    slide: () -> Float,
    scheme: ColorScheme,
    onLaunched: () -> Unit,
    onClose: () -> Unit,
    // The held icon is handed to the overlay so it can be drawn on the ring canvas and
    // dropped into a dock slot. Without this the tile could only move inside the grid.
    onHold: (String?) -> Unit = {},
    onHoldMove: (Offset) -> Unit = {},
    onHoldRelease: (Offset) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // Seed from the cache if the prefetch already landed; otherwise load in the
    // background and let the sheet show with an empty grid for a frame or two.
    val apps by produceState(initialValue = cachedApps().orEmpty()) {
        if (value.isEmpty()) {
            value = withContext(Dispatchers.IO) { loadLaunchableApps(context) }
        }
    }
    var dragged by remember { mutableStateOf<String?>(null) }
    // Absolute pointer position in the panel's own coordinate space. Using raw deltas
    // accumulated on the tile let the sheet's own translation add on top, which is why
    // the icon drifted far below the finger.
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    val dragIcon = remember(dragged) { apps.firstOrNull { it.packageName == dragged } }

    // Sheet rides 80% of the way up; the top 20% stays scrim, and tapping it closes.
    var containerH by remember { mutableStateOf(0) }
    var containerW by remember { mutableStateOf(0f) }
    // Height multiplier while the grab handle is being dragged down.
    // Height multiplier for the sheet. Plain state: mutating an Animatable from every
    // drag delta launched a coroutine per pixel of movement and that was the lag.
    var shrink by remember { mutableStateOf(1f) }
    val scope = rememberCoroutineScope()

    val density = LocalDensity.current
    // Rows are aspectRatio(0.78f) tall relative to their column width; derive the
    // grid's exact height so the sheet can hug it, then cap at the 80% cap.
    val cols = 4
    val rowCount = ((apps.size + cols - 1) / cols).coerceAtLeast(1)
    val gridWidthPx = containerW - with(density) { 12.dp.toPx() } * 2
    val cellW = (gridWidthPx - with(density) { 4.dp.toPx() } * (cols - 1)) / cols
    val cellH = cellW / 0.78f
    val handleH = with(density) { 32.dp.toPx() }
    val contentH = handleH + with(density) { 4.dp.toPx() } * 2 +
        rowCount * cellH + with(density) { 10.dp.toPx() } * (rowCount - 1)
    val fullH = contentH.coerceAtMost(containerH * 0.8f)
    val gridH = fullH - handleH
    // Visible top edge once the sheet has slid and been pushed down.
    val sheetTop = containerH - fullH * shrink
    // Window offset of this panel, so tile coords can be expressed in panel space.
    var panelWindowPos by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerH = it.height; containerW = it.width.toFloat() }
            .onGloballyPositioned {
                val next = it.positionInWindow()
                if (next != panelWindowPos) panelWindowPos = next
            }
            .pointerInput(sheetTop) {
                detectTapGestures(
                    onTap = { pos -> if (pos.y < sheetTop) onClose() },
                )
            }
            // A fast downward flick anywhere on the sheet shuts the drawer. detectDragGestures
            // sits on the outer box, so it sees drags the grid did not consume; the grid
            // scrolls vertically and swallows its own. A flick starting on a tile is
            // therefore handled by the sheet's own background and dead space.
            .pointerInput(sheetTop) {
                var total = 0f
                var startT = 0L
                detectDragGestures(
                    onDragStart = { total = 0f; startT = System.currentTimeMillis() },
                    onDragEnd = {
                        val dt = (System.currentTimeMillis() - startT).coerceAtLeast(1L)
                        // >900 px/s downward over a real distance is a flick.
                        if (total > 120f && total * 1000f / dt > 900f) onClose()
                    },
                    onDrag = { change, delta ->
                        total += delta.y
                        change.consume()
                    },
                )
            },
    ) {
        // Nothing is drawn until the container has been measured. On the first frame
        // containerH is 0, so fullH is 0 and the sheet used to pop in at full size the
        // instant onSizeChanged landed.
        if (containerH > 0) Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(with(density) { fullH.toDp() })
                .graphicsLayer {
                    // Translate the whole sheet down off the bottom edge instead of
                    // scaling it: scaling crushed the icons. Nothing is re-measured.
                    translationY = containerH * 0.8f * (1f - slide()) + fullH * (1f - shrink)
                }
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(scheme.surface),
        ) {
            // Grab handle: drag down to shrink the sheet, release to spring back open.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .pointerInput(fullH) {
                        var total = 0f
                        detectVerticalDragGestures(
                            onDragStart = { total = 0f },
                            onDragEnd = {
                                // A firm downward pull on the handle closes outright
                                // instead of springing back.
                                if (total > fullH * 0.25f) onClose()
                            },
                        ) { change, delta ->
                            change.consume()
                            total += delta
                            val pxPerUnit = (fullH * 0.75f).coerceAtLeast(1f)
                            shrink = (shrink - delta / pxPerUnit).coerceIn(0.25f, 1f)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(0.12f)
                        .height(5.dp)
                        .background(
                            scheme.onSurface.copy(alpha = 0.35f),
                            RoundedCornerShape(3.dp),
                        )
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                // Lazy layouts need a bounded height; give it exactly the content height
                // so the Column above can hug instead of stretching to the 80% cap.
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { gridH.toDp() }),
            ) {
                items(apps, key = { it.packageName }) { app ->
                    val isDragged = dragged == app.packageName
                    // Pointer coords arrive relative to the tile; remember the tile's
                    // offset inside this Box so the floating copy lands under the finger.
                    var tilePos by remember { mutableStateOf(Offset.Zero) }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .aspectRatio(0.78f)
                            // Only the held tile pays for a layer; a blanket alpha() put one
                            // on every tile and that was the scroll cost.
                            .then(
                                if (isDragged) Modifier.alpha(0f) else Modifier
                            )
                            .onGloballyPositioned { c ->
                                // Guarded: this fires on every layout pass, and writing the
                                // same value still invalidates the tile each time. With a
                                // full grid that was ~40 needless recompositions per pass.
                                val next = c.positionInWindow() - panelWindowPos
                                if (next != tilePos) tilePos = next
                            }
                            .pointerInput(app.packageName) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { start ->
                                        // start is tile-local; without tilePos the floating
                                        // copy flashed at the top-left before the first move.
                                        dragPos = start + tilePos
                                        dragged = app.packageName
                                        onHold(app.packageName)
                                        // Lifting an icon tucks the sheet away so the
                                        // drag has room; it comes back on release.
                                        scope.launch {
                                            animate(shrink, 0.25f) { v, _ -> shrink = v }
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        dragPos = change.position + tilePos
                                        onHoldMove(dragPos)
                                    },
                                    onDragEnd = {
                                        dragged = null
                                        scope.launch {
                                            animate(shrink, 1f) { v, _ -> shrink = v }
                                        }
                                        onHoldRelease(dragPos)
                                    },
                                    onDragCancel = {
                                        dragged = null
                                        scope.launch {
                                            animate(shrink, 1f) { v, _ -> shrink = v }
                                        }
                                        onHoldRelease(Offset.Unspecified)
                                    },
                                )
                            }
                            .clickable {
                                val launch = context.packageManager
                                    .getLaunchIntentForPackage(app.packageName)
                                if (launch != null) {
                                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { context.startActivity(launch) }
                                    onLaunched()
                                }
                            }
                            .padding(4.dp),
                    ) {
                        Image(
                            bitmap = app.icon,
                            contentDescription = app.label,
                            modifier = Modifier
                                .fillMaxWidth(0.72f)
                                .aspectRatio(1f),
                        )
                        Text(
                            text = app.label,
                            fontSize = 11.sp,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }

        // Floating copy of the held icon. Lives outside the LazyVerticalGrid's clip, so
        // it can travel anywhere on screen instead of being cut off at the sheet edge.
        val held = dragIcon
        if (held != null) {
            val d = with(density) { 56.dp.toPx() }
            Image(
                bitmap = held.icon,
                contentDescription = held.label,
                modifier = Modifier
                    .graphicsLayer {
                        translationX = dragPos.x - d / 2f
                        translationY = dragPos.y - d / 2f
                        scaleX = 1.12f
                        scaleY = 1.12f
                        alpha = 0.9f
                    }
                    .size(56.dp),
            )
        }
    }
}
