package rip.failed.hydrangea

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import android.content.Intent
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.painterResource
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.hypot

private val GradientA = Color(0xFF746CD9)
private val GradientB = Color(0xFFF170C7)

// Resting position: centred horizontally, biased below centre. Fractions of the screen,
// so it lands at the same place on any density.
private const val HomeYFraction = 0.62f + 0.02f

private fun homeOf(size: IntSize) =
    Offset(size.width / 2f, size.height * HomeYFraction)

private val RingRadius = 33.dp
private val RingStroke = 8.dp
private val TargetRadius = 13.dp

@Composable
fun RingOverlay(
    onDismiss: () -> Unit,
    onSettings: () -> Unit,
    // Set from outside (a Tasker HIDE) to ask for the animated exit. The service cannot
    // remove the view mid-gesture, so the request comes through composition instead.
    dismissRequest: State<Boolean> = mutableStateOf(false),
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    // Scrim is dark regardless of system theme, so the palette follows the dark scheme.
    val scheme =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
            dynamicDarkColorScheme(context)
        else darkColorScheme()
    val ringColor = if (isDark) scheme.primary else scheme.inversePrimary
    // Panel uses the scheme's surface so it reads as part of the same theme.
    val surfaceColor = scheme.surface
    // Two-stop sweep. A at 0.0, B at 1.0: the wrap at the seam is a hard cut from B
    // back to A, which is accepted deliberately.
    val accentStops = remember { arrayOf(0f to GradientA, 1f to GradientB) }

    val density = LocalDensity.current
    val radiusPx = with(density) { RingRadius.toPx() }
    val strokePx = with(density) { RingStroke.toPx() }
    val targetRadiusPx = with(density) { TargetRadius.toPx() }

    val center = remember { Animatable(Offset.Unspecified, Offset.VectorConverter) }
    val scale = remember { Animatable(1f) }
    // Plain state during a drag: the pointer scope is restricted and cannot suspend on snapTo.
    var dragPos by remember { mutableStateOf(Offset.Unspecified) }
    var layoutSize by remember { mutableStateOf(IntSize.Zero) }
    var hovered by remember { mutableStateOf<String?>(null) }
    // Must be Compose state, not an AtomicBoolean: changing the pointerInput key is what
    // tears the gesture modifier down after handoff.
    var handedOff by remember { mutableStateOf(false) }
    // Gear reaction during handoff: 1 = idle, animates up to swell and brighten.
    val gearAccent = remember { Animatable(0f) }
    // Same reaction for the drawer icon. Without it the drawer side only had the binary
    // hover state, so its icon snapped instead of mirroring the gear's swell.
    val drawerAccent = remember { Animatable(0f) }
    // Targets stay hidden until the ring is actually being dragged, so the resting ring is
    // clean and the icons read as options appearing once you commit to a gesture.
    val targetReveal = remember { Animatable(0f) }
    // Whole-overlay fade. Starts at 0 and ramps in with the intro; starting at 1 snapped
    // the scrim on at full strength a frame before the ring began growing.
    val overlayAlpha = remember { Animatable(0f) }
    // Opening choreography: the ring fades in first, the dock follows shortly after.
    val ringIntro = remember { Animatable(0f) }
    val dockIntro = remember { Animatable(0f) }
    // Dock slots and their icons, loaded off the main thread: the prefs read plus one
    // PackageManager query per slot was paid inside the first composition, and
    // PackageManager serialises behind a global lock. Declared here because the intro
    // effect gates on dockLoaded.
    var dockSlots by remember { mutableStateOf(emptyMap<Int, String>()) }
    var dockIcons by remember { mutableStateOf(emptyMap<Int, ImageBitmap>()) }
    var dockLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val slots = withContext(Dispatchers.IO) { Dock.load(context) }
        dockSlots = slots
        dockIcons = withContext(Dispatchers.IO) {
            slots.mapValues { (_, pkg) ->
                runCatching {
                    context.packageManager.getApplicationIcon(pkg)
                        .toCircleBitmap(96)
                        .asImageBitmap()
                }.getOrNull()
            }.filterValues { it != null }.mapValues { it.value!! }
        }
        dockLoaded = true
    }
    // Exit choreography mirrors the intro: dock leaves, then the ring, then the window.
    suspend fun playExit() {
        runCatching {
            coroutineScope {
                launch { dockIntro.animateTo(0f, tween(180, easing = FastOutSlowInEasing)) }
                delay(70)
                launch { ringIntro.animateTo(0f, tween(200, easing = FastOutSlowInEasing)) }
                delay(60)
                launch { overlayAlpha.animateTo(0f, tween(180, easing = FastOutSlowInEasing)) }
            }
        }
    }
    // One exit path, and idempotent: the ring's own gesture, a drawer launch tap and an
    // external request can all arrive, and only the first plays the animation.
    var exiting by remember { mutableStateOf(false) }
    suspend fun exit() {
        if (exiting) return
        exiting = true
        playExit()
        onDismiss()
    }
    // External hide request (Tasker HIDE).
    LaunchedEffect(dismissRequest.value) {
        if (dismissRequest.value) exit()
    }
    LaunchedEffect(Unit) {
        coroutineScope {
            // Longer and starting with the ring: the scrim is the slowest layer, so a
            // short fade over a growing ring read as a hard cut.
            launch { overlayAlpha.animateTo(1f, tween(340, easing = LinearOutSlowInEasing)) }
            launch { ringIntro.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
            delay(40)
            // Hold the dock until its slots and icons are in, else it animates up empty
            // and pops once the load lands.
            snapshotFlow { dockLoaded }.first { it }
            launch { dockIntro.animateTo(1f, tween(520, easing = FastOutSlowInEasing)) }
        }
    }
    // Prefetch the app list while the ring is up, so opening the drawer does not pay
    // for every icon decode in one visible spike.
    LaunchedEffect(Unit) {
        if (cachedApps() == null) {
            withContext(Dispatchers.IO) { loadLaunchableApps(context) }
        }
    }

    // App drawer: slides up from the bottom once a ring release lands on the
    // drawer target.
    var drawerOpen by remember { mutableStateOf(false) }
    val drawerSlide = remember { Animatable(0f) }

    // Continuous rotation for the ring gradient. A Canvas only repaints when a read state
    // changes, so this has to be an Animatable loop rather than a time-based angle.
    // Cancelled while the ring is hidden: an infinite loop kept the whole canvas
    // recomposing behind the drawer for a rotation nobody could see.
    val sweep = remember { Animatable(0f) }
    // derivedStateOf, not a plain read: ringIntro.value changes every frame of the intro,
    // which would re-key the effect below on each one and restart the sweep.
    val ringOnScreen by remember {
        derivedStateOf { !drawerOpen && ringIntro.value > 0f }
    }
    LaunchedEffect(ringOnScreen) {
        if (!ringOnScreen) return@LaunchedEffect
        while (true) {
            // Wrap via the angle, not the Animatable: sweeping to an ever-growing
            // target lost precision and stalled. Reset while the value is a multiple
            // of 360, which is the same angle as 0.
            sweep.snapTo(sweep.value % 360f)
            sweep.animateTo(sweep.value + 360f, tween(1500, easing = LinearEasing))
        }
    }
    // Launch choreography: a dock icon animates to screen centre, swells, then the ring
    // collapses into it and the app opens.
    var launchPkg by remember { mutableStateOf<String?>(null) }
    val launchIcon = remember(launchPkg) {
        launchPkg?.let {
            runCatching {
                context.packageManager.getApplicationIcon(it)
                    .toCircleBitmap(192)
                    .asImageBitmap()
            }.getOrNull()
        }
    }
    val launchPos = remember { Animatable(Offset.Unspecified, Offset.VectorConverter) }
    val launchScale = remember { Animatable(0f) }
    // 1 -> 0 across the icon's grow phase: the ring shrinks into the swelling icon and
    // is swallowed by it. Its own value, so the two are free to move oppositely.
    val launchRingFade = remember { Animatable(0f) }
    // The hover border rides along with a launching icon: 0 = none, else the border's
    // alpha, so it can be faded independently of the icon's own scale.
    // Border alpha for a launching icon, plus its own size so it can shrink while the
    // icon grows. Starts at the hovered slot's size.
    val uiScope = rememberCoroutineScope()

    val gearPainter = painterResource(R.drawable.ic_gear)

    val drawerPainter = painterResource(R.drawable.ic_apps)
    // Icon currently held out of the drawer, drawn on this canvas so it can travel
    // anywhere on screen and land in a slot.
    var heldPkg by remember { mutableStateOf<String?>(null) }
    val heldIcon = remember(heldPkg) {
        heldPkg?.let {
            runCatching {
                context.packageManager.getApplicationIcon(it)
                    .toCircleBitmap(96)
                    .asImageBitmap()
            }.getOrNull()
        }
    }
    // Where the drop will land, for highlighting.
    var dockHot by remember { mutableStateOf<Int?>(null) }
    // The held icon needs its own position. Sharing dragPos meant the ring gesture
    // clearing it to Unspecified also blanked the held icon mid-drag.
    var holdPos by remember { mutableStateOf(Offset.Unspecified) }
    // 0 = free, 1 = ring is seated on a slot. Drives the grow and the counter-gradient
    // border that marks the lock.
    val dockLock = remember { Animatable(0f) }
    // Slot centre the ring is currently seated on, or null. Held across drag deltas so
    // the ring stays put instead of tracking the finger again.
    var snappedTo by remember { mutableStateOf<Offset?>(null) }
    // Slot whose icon is currently in flight, so it is not drawn in place as well.
    var hiddenSlot by remember { mutableStateOf<Int?>(null) }
    // Whether the carried icon came from the drawer, which decides what a miss does.
    var heldFromDrawer by remember { mutableStateOf(false) }
    // Read inside pointerInput via .value: adding these to the pointerInput keys would
    // tear the gesture down the moment a slot is grabbed.
    val slotsRef = rememberUpdatedState(dockSlots)
    // A hit on an EMPTY slot is not a lock: gating only the seat let the ring shrink onto
    // empty slots because dockLock ramps off dockHot. Every assignment goes through this.
    fun dockHitOf(p: Offset, anchor: Offset): Int? =
        Dock.hit(p, anchor, radiusPx)?.takeIf { slotsRef.value.containsKey(it) }
    val heldRef = rememberUpdatedState(heldPkg)

    // Slot -> centre -> swell -> hand off. Mirrors the drawer handoff in feel: the ring
    // collapses while the icon grows, then the icon itself shrinks away as the app opens.
    suspend fun launchFromDock(pkg: String) {
        // Drive the sweep to pink-up rather than sleeping for a computed duration: the
        // sleep assumed a fixed 1500ms/rev and drifted against the real clock, stopping
        // short of the target. animateTo cancels the loop's in-flight revolution, lands
        // exactly, then the loop resumes from there.
        if (ringIntro.value > 0f) {
            val toTarget = ((270f - sweep.value) % 360f + 360f) % 360f
            sweep.animateTo(sweep.value + toTarget, tween(400, easing = LinearEasing))
        }
        launchPkg = pkg
        // Hide the source slot's icon, otherwise it is drawn twice: once staying in the
        // slot and once as the travelling copy.
        hiddenSlot = dockSlots.entries.firstOrNull { it.value == pkg }?.key
        val target = Offset(layoutSize.width / 2f, layoutSize.height / 2f)
        // Ring and icon travel to the middle together, then the icon swells while the
        // ring collapses into it.
        launchPos.snapTo(center.value)
        // Starts at the hovered slot's swollen size, not 1x.
        launchScale.snapTo(1.22f)
        launchRingFade.snapTo(1f)
        coroutineScope {
            launch { center.animateTo(target, tween(340, easing = FastOutSlowInEasing)) }
            launch { launchPos.animateTo(target, tween(340, easing = FastOutSlowInEasing)) }
        }
        // Icon holds its hover size, grows to 4x while the border closes onto it, then
        // both shrink away. Animatable cancels an in-flight animateTo, so the icon's
        // grow/shrink is sequenced inside one coroutine and the border runs alongside.
        coroutineScope {
            launch {
                launchScale.animateTo(4f, tween(240, easing = FastOutSlowInEasing))
                launchScale.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
            }
            launch { scale.animateTo(0f, tween(220, easing = FastOutSlowInEasing)) }
            // Ring collapses over the icon's grow, so the icon overtakes it.
            launch { launchRingFade.animateTo(0f, tween(240, easing = FastOutSlowInEasing)) }
        }
        // Launch only once the shrink has actually played, then tear down. Firing
        // startActivity first and onDismiss() straight after cut the animation off.
        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(launch) }
        }
        // Let the system window animation take over before the overlay goes away.
        // launchPkg stays set: clearing it here made dockShown true again while
        // dockIntro was still high, so the dock flashed back for the exit fade.
        delay(120)
        exit()
        // Cleared last: the ring rides hiddenSlot to stay seated through the exit fade.
        hiddenSlot = null
    }

    // Pick a dock icon up. The same held-icon plumbing the drawer uses, so release
    // handling (drop on a slot, or nowhere to remove) is shared.
    fun handleDockPickup(slot: Int) {
        val pkg = dockSlots[slot] ?: return
        // Remove from its current slot immediately; dropping back on it re-adds it.
        val next = dockSlots - slot
        dockSlots = next
        // Icons are no longer derived from dockSlots, so the freed slot's old icon has
        // to be dropped or it would be redrawn under whatever lands there next.
        dockIcons = dockIcons - slot
        Dock.save(context, next)
        heldFromDrawer = false
        heldPkg = pkg
        holdPos = Dock.positions(homeOf(layoutSize), radiusPx).getOrNull(slot)
            ?: Offset.Unspecified
    }

    // Holding is the one way an icon enters a slot, whether it came from the drawer or
    // from an existing slot. Release over a slot commits it there; release elsewhere
    // puts the drawer back.
    fun handleDrop(p: Offset) {
        val pkg = heldPkg
        val fromDrawer = heldFromDrawer
        heldPkg = null
        heldFromDrawer = false
        dockHot = null
        holdPos = Offset.Unspecified
        if (pkg == null) return
        val anchor = if (layoutSize != IntSize.Zero) homeOf(layoutSize) else Offset.Unspecified
        val slot =
            if (p == Offset.Unspecified || anchor == Offset.Unspecified) null
            else Dock.hit(p, anchor, radiusPx)
        if (slot != null) {
            // Moving a slot to another slot clears the old one.
            val next = dockSlots.filterValues { it != pkg } + (slot to pkg)
            dockSlots = next
            // drawSlot looks up by index alone, so an icon left on a vacated index would
            // be drawn under whatever the next occupant is. Keep only the live indices.
            dockIcons = dockIcons.filterKeys { next.containsKey(it) }
            Dock.save(context, next)
            // Icons are no longer derived from dockSlots, so a newly seated package
            // needs decoding here or it would never draw. Always re-decode: an icon
            // left at this index by a previous occupant must not stand in for this one.
            uiScope.launch {
                val icon = withContext(Dispatchers.IO) {
                    runCatching {
                        context.packageManager.getApplicationIcon(pkg)
                            .toCircleBitmap(96)
                            .asImageBitmap()
                    }.getOrNull()
                }
                if (icon != null && dockSlots[slot] == pkg) {
                    dockIcons = dockIcons + (slot to icon)
                }
            }
            uiScope.launch {
                drawerSlide.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
                drawerOpen = false
                if (anchor != Offset.Unspecified) center.snapTo(anchor)
                scale.snapTo(1f)
            }
        } else if (fromDrawer) {
            // Dropped off a drawer icon with no slot: put the drawer back.
            uiScope.launch { drawerSlide.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
        } else if (drawerOpen) {
            // Dock icon dropped away from a slot while the drawer was up: it is gone, but
            // the sheet was dimmed on pickup and would otherwise sit at 0.05 forever.
            uiScope.launch { drawerSlide.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
        }
        // A dock icon released over empty space is simply gone: it was already removed
        // from its slot on pickup, so nothing further is needed.
    }


    Box(modifier = Modifier.fillMaxSize()) {
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                layoutSize = size
                if (center.value == Offset.Unspecified && size.width > 0) {
                    uiScope.launch { center.snapTo(homeOf(size)) }
                }
            }
            // Keyed on handedOff: once the handoff fires the modifier is torn down and
            // replaced, so pointerInput is no longer live. Guarding *inside* awaitEachGesture
            // with an early return made it spin: the block returned without suspending,
            // ForEachGesture looped on isActive, and the main thread never left the
            // MotionEvent dispatch (the 5s ANR).
            // heldPkg is NOT a key: picking a dock icon up sets it, and a key change
            // cancels this coroutine mid-await, which wedges the gesture scope and
            // freezes the overlay. Guard with a ref instead.
            .pointerInput(radiusPx, layoutSize, handedOff) {
                if (layoutSize == IntSize.Zero || handedOff) return@pointerInput
                if (heldRef.value != null) return@pointerInput
                val home = homeOf(layoutSize)
                val gear = SettingsTarget.position(layoutSize)
                val drawerPos = DrawerTarget.position(layoutSize)

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)

                    // Long-press a filled dock slot to pick its icon up for moving or
                    // removal. Elapsed clock, not withTimeoutOrNull: cancelling that scope
                    // mid-awaitPointerEvent wedges the gesture scope and freezes the overlay.
                    var picked: Int? = null
                    val slotAtDown = Dock.hit(down.position, home, radiusPx)
                    if (slotAtDown != null && slotsRef.value.containsKey(slotAtDown)) {
                        val deadline = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            // Any motion past slop, or a lift, cancels the press.
                            if (!ch.pressed) break
                            if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                            if (ch.uptimeMillis >= deadline) {
                                picked = slotAtDown
                                break
                            }
                        }
                    }
                    if (picked != null) {
                        handleDockPickup(picked)
                        var last = down.position
                        while (true) {
                            val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            last = ch.position
                            holdPos = last
                            dockHot = dockHitOf(last, home)
                            ch.consume()
                            if (!ch.pressed) break
                        }
                        handleDrop(last)
                        return@awaitEachGesture
                    }

                    // While the drawer is up the panel owns every touch: it sits on top
                    // of this canvas and handles tap-outside and flick-to-close itself.
                    // Swallow here so a stray event that reaches the canvas does not
                    // start a ring drag underneath the sheet.
                    if (drawerOpen) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                        return@awaitEachGesture
                    }
                    val grab = hypot(
                        down.position.x - center.value.x,
                        down.position.y - center.value.y,
                    )

                    // A gesture starting outside the ring dismisses. One starting inside owns
                    // the ring until lift, even when the finger outruns it.
                    if (grab > radiusPx * scale.value * 1.6f) {
                        // Fade the whole overlay out first; onDismiss tears the window down,
                        // which would otherwise cut straight to nothing.
                        uiScope.launch { exit() }
                        return@awaitEachGesture
                    }

                    uiScope.launch {
                        targetReveal.snapTo(0f)
                        scale.animateTo(1.4f, spring(stiffness = Spring.StiffnessMediumLow))
                    }

                    var pointer = down.id
                    var ended = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointer } ?: break
                        if (!change.pressed) {
                            change.consume()
                            ended = true
                            break
                        }
                        // First real movement reveals the targets; a tap does not.
                        if (targetReveal.value == 0f &&
                            hypot(
                                change.position.x - down.position.x,
                                change.position.y - down.position.y,
                            ) > 6f
                        ) {
                            uiScope.launch {
                                targetReveal.animateTo(1f, tween(180))
                            }
                        }
                        val r = radiusPx * scale.value
                        hovered = when {
                            hitTest(change.position, r, drawerPos, targetRadiusPx) ->
                                DrawerTarget.id
                            hitTest(change.position, r, gear, targetRadiusPx) ->
                                SettingsTarget.id
                            else -> null
                        }
                        val anchorNow = homeOf(layoutSize)
                        // Break the seat once the finger pulls well clear of the slot.
                        val cur = snappedTo
                        if (cur != null && (change.position - cur).getDistance() > radiusPx * 0.9f) {
                            snappedTo = null
                        }
                        val prevHot = dockHot
                        // Test against the finger, not the seated ring, or the seat can never
                        // be re-acquired after breaking.
                        dockHot = if (layoutSize != IntSize.Zero && snappedTo == null)
                            dockHitOf(change.position, anchorNow)
                        else dockHot
                        if (dockHot != prevHot) {
                            uiScope.launch {
                                dockLock.animateTo(
                                    if (dockHot != null) 1f else 0f,
                                    tween(180, easing = FastOutSlowInEasing),
                                )
                            }
                            // Seat only on a slot holding an app.
                            val newly = dockHot?.takeIf { dockSlots.containsKey(it) }
                            if (newly != null) {
                                Dock.positions(anchorNow, radiusPx).getOrNull(newly)?.let { snappedTo = it }
                            }
                        }
                        // Written ONCE, after the seat is decided. Assigning the finger
                        // position first and the slot position later in a launched
                        // coroutine raced, which is why it snapped then jumped back.
                        val seat = snappedTo
                        dragPos = seat ?: change.position
                        if (seat != null) uiScope.launch { center.snapTo(seat) }
                        change.consume()
                    }

                    val released = dragPos
                    // An empty slot is not a hit: the ring must settle home rather
                    // than park on a slot with no app in it.
                    val slotHit = dockHot?.takeIf { dockSlots.containsKey(it) }
                    val hitId = hovered
                    val hit = hitId != null || slotHit != null
                    // Keep hover latched on a hit: clearing it here drops the icon highlight
                    // for the frames before gearAccent ramps, which reads as a flicker.
                    if (!(ended && hit)) hovered = null
                    // Release over an empty slot must also drop the hover, or the
                    // slot stays highlighted with nothing seated in it.
                    if (ended && slotHit == null && dockHot != null) {
                        dockHot = null
                        uiScope.launch { dockLock.animateTo(0f, tween(180, easing = FastOutSlowInEasing)) }
                    }
                    if (ended && hit) {
                        uiScope.launch {
                            // Latch onto the finger first, else the first animateTo has no
                            // distance to travel and the ring appears not to move.
                            center.snapTo(released)
                            dragPos = Offset.Unspecified

                            // Anticipation: tip out, then collapse INSIDE the icon radius so
                            // it reads as passing behind it. Icon swells and brightens.
                            if (slotHit != null) {
                                // Ring dragged onto a slot: open it if filled, otherwise
                                // just settle there.
                                launchFromDock(dockSlots.getValue(slotHit))
                            }
                            val dest = if (hitId == DrawerTarget.id) drawerPos else gear
                            if (hitId == SettingsTarget.id) {
                                launch { gearAccent.animateTo(1f, tween(240)) }
                            }
                            if (hitId == DrawerTarget.id) {
                                launch { drawerAccent.animateTo(1f, tween(240)) }
                            }
                            // Same seat-on-the-icon behaviour as the dock hover: snap to the
                            // icon centre rather than travelling to it. Travelling read as the
                            // ring chasing the finger instead of locking on.
                            center.snapTo(dest)
                            // The ring shrinks away under the icon while the icon holds
                            // its hover size. Previously the ring swelled to 1.18 off a
                            // 1.0 base, so the ring's band flared then vanished and the
                            // icon looked like it was shrinking.
                            launch {
                                scale.animateTo(0f, tween(320, easing = LinearOutSlowInEasing))
                            }
                            delay(320)
                            // Fade only AFTER the swell/collapse, matching the gear's
                            // handoff timing. Starting it at t=0 raced the 240ms accent
                            // ramp, so the icon dimmed before it grew -- the drawer stopped
                            // mirroring the gear.
                            launch { drawerAccent.animateTo(0f, tween(200)) }
                            if (hitId == DrawerTarget.id) {
                                // Sheet starts rising as the ring finishes collapsing, so the
                                // two read as one movement instead of a pause then a slide.
                                drawerOpen = true
                                launch {
                                    drawerSlide.animateTo(1f, tween(600, easing = FastOutSlowInEasing))
                                    targetReveal.animateTo(0f, tween(200))
                                }
                                // Ring state is deliberately NOT restored here. Setting
                                // drawerOpen only takes effect next frame, so a snapTo in
                                // this same dispatch pops the ring back to full size for
                                // one visible frame before the gate hides it. It is
                                // restored when the sheet closes instead.
                            } else {
                                handedOff = true
                                onSettings()
                            }
                        }
                    } else {
                        uiScope.launch {
                            // Icons fade back out as the ring settles, so the resting state
                            // is clean again.
                            launch { targetReveal.animateTo(0f, tween(160)) }
                            if (released != Offset.Unspecified) {
                                center.snapTo(released)
                                dragPos = Offset.Unspecified
                            }
                            scale.animateTo(1f, spring(stiffness = Spring.StiffnessMedium))
                            center.animateTo(
                                home,
                                spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessLow,
                                ),
                            )
                        }
                    }
                }
            },
    ) {
        // Scrim fades to fully transparent at the bottom so the device's own gesture area
        // and nav bar stay readable and tappable-looking underneath.
        val fade = overlayAlpha.value
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.42f * fade),
                0.55f to Color.Black.copy(alpha = 0.30f * fade),
                1f to Color.Transparent,
            ),
        )

        val gear = SettingsTarget.position(layoutSize)
        val drawerPos = DrawerTarget.position(layoutSize)
        val isHovered = hovered == SettingsTarget.id
        // Accent outranks hover so the icon stays lit through the handoff animation.
        val accent = gearAccent.value
        val gearScale = when {
            accent > 0f -> 1.15f + 0.35f * accent
            isHovered -> 1.15f
            else -> 1f
        }
        // Targets are hidden while the ring sits at rest; they fade in on the first
        // movement of a drag. Do NOT early-return here — the ring itself must still paint.
        // Gear and drawer ride in with the dock, not the ring.
        val reveal = targetReveal.value * dockIntro.value
        if (reveal > 0f) {
            val gearAlpha = when {
                accent > 0f || isHovered -> reveal
                else -> 0.45f * reveal
            } * fade
            val side = targetRadiusPx * 2f * gearScale
            // Black disc behind the glyph so it reads against wallpaper. Scales with the
            // icon, so it swells through the handoff too. Slightly wider than the glyph so
            // there is a little breathing room rather than the glyph touching the edge.
            drawCircle(
                color = Color.Black.copy(alpha = 0.72f * gearAlpha),
                radius = side / 2f + 3.dp.toPx(),
                center = gear,
            )
            translate(left = gear.x - side / 2f, top = gear.y - side / 2f) {
                with(gearPainter) {
                    draw(
                        size = Size(side, side),
                        alpha = gearAlpha,
                        colorFilter = ColorFilter.tint(ringColor),
                    )
                }
            }

            val drawerHot = hovered == DrawerTarget.id
            val drawerAccentV = drawerAccent.value
            val drawerScale = when {
                drawerAccentV > 0f -> 1.15f + 0.35f * drawerAccentV
                drawerHot -> 1.15f
                else -> 1f
            }
            val drawerSide = targetRadiusPx * 2f * drawerScale
            val drawerAlpha =
                (if (drawerAccentV > 0f || drawerHot) reveal else 0.45f * reveal) * fade
            drawCircle(
                color = Color.Black.copy(alpha = 0.72f * drawerAlpha),
                radius = drawerSide / 2f + 3.dp.toPx(),
                center = drawerPos,
            )
            translate(left = drawerPos.x - drawerSide / 2f, top = drawerPos.y - drawerSide / 2f) {
                with(drawerPainter) {
                    draw(
                        size = Size(drawerSide, drawerSide),
                        alpha = drawerAlpha,
                        colorFilter = ColorFilter.tint(ringColor),
                    )
                }
            }
        }

        // The ring itself is not drawn while the drawer is open: it gets reset to home
        // at full size behind the sheet, and that reset was visible as an awkward pop.
        val ringVisible = !drawerOpen

        val landed = if (dragPos != Offset.Unspecified) dragPos else center.value
        val c =
            if (landed == Offset.Unspecified && layoutSize != IntSize.Zero)
                homeOf(layoutSize)
            else landed
        // Dock slots. Drawn whenever the ring is on screen, so filled ones are always
        // visible. Arms only appear while something is being dragged, to keep the
        // resting overlay clean.
        // Slots are anchored to the resting home position, NOT to the ring. They stay
        // put and the ring is dragged over them to activate one.
        // Both ring fading and a launch in flight suppress the dock: during a launch the
        // icon and ring travel to the centre and the slots must not linger behind them.
        val anchor = if (layoutSize != IntSize.Zero) homeOf(layoutSize) else Offset.Unspecified
        // Dock rides in after the ring: sharing one alpha would make them appear together.
        val dockAlpha = fade * dockIntro.value
        // NOT gated on ringVisible: an icon held out of the drawer has the sheet open,
        // and the empty slots it can be dropped into must still show.
        val dockShown = anchor != Offset.Unspecified && dockAlpha > 0f && launchPkg == null
        val slotR = Dock.slotRadius(radiusPx)
        val slots = if (dockShown) Dock.positions(anchor, radiusPx) else emptyList()
        val slotAlpha = if (heldPkg != null) dockAlpha else dockAlpha * 0.55f
        val lock = dockLock.value
        // During a launch dockShown goes false (launchPkg != null), which nulled the hot
        // slot and snapped the ring back to the wide band mid-collapse. Hold it on the
        // launch slot instead, so it stays tight while scale takes it to zero.
        val hotIndex = if (dockShown) dockHot else hiddenSlot
        // The ring doubles as the hover ring: once seated on a slot it collapses onto
        // that slot's icon instead of staying a wide band around the centre. Radius and
        // stroke match the removed standalone border exactly.
        fun drawRing() {
            // During a launch the dock's own scale runs to 0, which killed the ring
            // mid-flight. The launch drives the ring with launchRingFade instead.
            val alive = if (launchPkg != null) launchRingFade.value > 0f else scale.value > 0f
            if (c == Offset.Unspecified || !alive || !ringVisible) return
            // Seated only once the lock ramps up, so the collapse eases in with the rest
            // of the hover swell instead of snapping.
            // During a launch the ring rides the travelling icon, not the fixed slot it
            // came from -- seating it on the slot left it behind at the dock.
            val hotPos =
                if (launchPkg != null) launchPos.value.takeIf { it != Offset.Unspecified }
                else if (hotIndex != null) slots.getOrNull(hotIndex)
                else null
            // A launch counts as seated whatever the lock reads: gating on lock let the
            // ring snap back to the centre mid-collapse if the lock dipped.
            val seatedPos = if (launchPkg != null || lock > 0f) hotPos else null
            val rc = seatedPos ?: c
            val rr =
                // Fixed size, shrunk by launchRingFade: the icon grows past it and
                // hides it. Scaling with launchScale kept the two apart the whole way.
                if (launchPkg != null) (slotR * 1.22f + 7.5.dp.toPx()) * launchRingFade.value
                // NOT scaled: hovering the dock animates scale to 1.4, which made the
                // seated ring 1.4x too big. Only the launch path collapses the ring.
                else if (seatedPos != null) slotR * (1f + 0.22f * lock) + 7.5.dp.toPx()
                else radiusPx * scale.value
            // Rotate the gradient's start/end about the centre. Both offsets live in the
            // same coordinate space as the centre, so the sweep tracks it as it moves.
            val a = Math.toRadians(sweep.value.toDouble())
            val reach = rr * 1.6f
            val dx = (Math.cos(a) * reach).toFloat()
            val dy = (Math.sin(a) * reach).toFloat()
            drawCircle(
                // accentStops is built once, not per frame: drawCircle re-runs on every
                // animation frame of the sweep.
                brush = Brush.linearGradient(
                    *accentStops,
                    start = Offset(rc.x - dx, rc.y - dy),
                    end = Offset(rc.x + dx, rc.y + dy),
                ),
                radius = rr,
                center = rc,
                // Stroke scales with the ring, else a full-width band survives at
                // radius 0 and the circle never actually vanishes. Launch uses its own
                // scale, or the stroke thinned out while the ring was still travelling.
                style = Stroke(
                    // Seated band runs 1px thinner: the gradient area reads as heavier at
                    // slot size than it does on the wide band. Radius is untouched.
                    width = when {
                        launchPkg != null -> strokePx * launchRingFade.value
                        seatedPos != null -> (strokePx - 1.dp.toPx()).coerceAtLeast(1.dp.toPx())
                        else -> strokePx * scale.value
                    },
                ),
                alpha = fade * ringIntro.value,
            )
        }
        // Drawn in two passes: every other slot, then the ring, then the hovered slot.
        // The ring has to pass over the dock, but the hovered icon has to pass over the
        // ring, so a single ordering cannot serve both.
        fun drawSlot(i: Int, pos: Offset) {
            val hot = dockHot == i
            val filled = dockSlots.containsKey(i)
            // Empty slots are only a drop hint while something is being carried.
            if (!filled && heldPkg == null) return
            // Only the hovered slot swells.
            val grow = if (hot) 1f + 0.22f * lock else 1f
            val r = slotR * grow
            // A slot whose package no longer resolves must not paint: the disc would
            // show with no icon over it.
            if (filled && dockIcons[i] == null) return
            if (filled) {
                // Backing disc, inset so the icon's antialiased edge always lands on
                // it rather than on bare wallpaper. Drawn at r minus a hair because
                // a full-radius disc peeked past the icon's circular mask.
                drawCircle(
                    color = Color.White.copy(alpha = dockAlpha),
                    radius = r - 0.5.dp.toPx(),
                    center = pos,
                )
            } else {
                // Empty slots are outlines only.
                drawCircle(
                    color = Color.White.copy(alpha = 0.4f * slotAlpha),
                    radius = r,
                    center = pos,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
            if (i != hiddenSlot) dockIcons[i]?.let { icon ->
                // dstSize is an IntSize, so it truncates. Hitting the disc's exact
                // float radius first and drawing at ceil keeps the icon covering the
                // disc; the old toInt() left up to a pixel of white exposed all round.
                val side = ceil(r * 2f).toInt()
                translate(left = pos.x - side / 2f, top = pos.y - side / 2f) {
                    drawImage(
                        image = icon,
                        dstSize = IntSize(side, side),
                        alpha = dockAlpha,
                    )
                }
            }
        }
        // First pass: everything except the hovered slot.
        slots.forEachIndexed { i, pos -> if (i != hotIndex) drawSlot(i, pos) }

        // The ring goes over the resting dock. When seated it has already collapsed onto
        // the hovered slot, so it has to be drawn BEFORE that slot's icon, or it paints
        // over the icon it is ringing.
        drawRing()

        // Second pass: the hovered slot, over the ring.
        if (hotIndex != null && hotIndex in slots.indices) drawSlot(hotIndex, slots[hotIndex])
        // Launching icon, drawn over everything.
        val li = launchIcon
        val lp = launchPos.value
        if (li != null && lp != Offset.Unspecified && launchScale.value > 0f) {
            // Same radius the dock draws the launching icon at, so the icon picks up at
            // exactly its on-slot size.
            val iconR = Dock.slotRadius(radiusPx) * launchScale.value
            val d = iconR * 2f
            translate(left = lp.x - d / 2f, top = lp.y - d / 2f) {
                drawImage(
                    image = li,
                    dstSize = IntSize(ceil(d).toInt(), ceil(d).toInt()),
                    alpha = fade,
                )
            }
        }
    }


    // App grid layer: Compose, not canvas, so it can hold real clickable tiles.
    // Mounted as soon as the drawer is requested, not when the slide starts, so it can
    // measure and hit the app cache while still invisible. Otherwise the first frames of
    // the slide render nothing and the sheet appears part-way up.
    if (drawerOpen) {
        AppDrawerPanel(
            slide = { drawerSlide.value },
            scheme = scheme,
            onHold = { pkg ->
                heldPkg = pkg
                heldFromDrawer = true
                // Drawer all but vanishes while an icon is out, so the dock has the
                // screen to itself.
                uiScope.launch { drawerSlide.animateTo(0.05f, tween(260, easing = FastOutSlowInEasing)) }
            },
            onHoldMove = { p ->
                holdPos = p
                val a = if (layoutSize != IntSize.Zero) homeOf(layoutSize) else Offset.Unspecified
                dockHot = if (a != Offset.Unspecified) dockHitOf(p, a) else null
            },
            onHoldRelease = { p -> handleDrop(p) },
            onLaunched = { uiScope.launch { exit() } },
            onClose = {
                // A flick or an outside tap shuts the drawer itself and leaves the ring
                // where it was; only the ring's own dismiss gesture ends the overlay.
                uiScope.launch {
                    drawerSlide.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
                    drawerOpen = false
                    if (layoutSize != IntSize.Zero) center.snapTo(homeOf(layoutSize))
                    scale.snapTo(1f)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }

    // Held icon lives above the sheet. Drawn inside the main Canvas it was painted
    // underneath the drawer, because the panel is a later sibling.
    val hi = heldIcon
    val hp = holdPos
    if (hi != null && hp != Offset.Unspecified) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Matches the slot it will land in, so it does not visibly shrink on drop.
            val d = Dock.slotRadius(radiusPx) * 2f
            translate(left = hp.x - d / 2f, top = hp.y - d / 2f) {
                drawImage(image = hi, dstSize = IntSize(d.toInt(), d.toInt()))
            }
        }
    }
    }
}

/**
 * Icon already cut to a circle, so the canvas never has to clip it.
 *
 * Clipping an AdaptiveIconDrawable to a circular path on the canvas means two
 * antialiased mask edges at slightly different scales. The transparent gap between them
 * is where the white disc behind the slot showed through -- the pale rim on every icon.
 * Masking once here leaves a single edge.
 */
private fun Drawable.toCircleBitmap(sizePx: Int): Bitmap {
    // Drawn larger than the target and downscaled, so the mask's antialiased rim lands
    // outside the final bounds instead of inside them. At exactly sizePx the rim is the
    // outermost pixels, filtering during drawImage blends them toward transparent, and
    // the white disc under the slot showed through as a pale ring.
    val over = sizePx * 2
    val src = Bitmap.createBitmap(over, over, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(src)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val inner = toBitmap(over, over)
    val mask = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    mask.shader = android.graphics.BitmapShader(
        inner,
        android.graphics.Shader.TileMode.CLAMP,
        android.graphics.Shader.TileMode.CLAMP,
    )
    // Radius padded out by a pixel so the rim is solid at the crop line.
    canvas.drawCircle(over / 2f, over / 2f, over / 2f + 1f, mask)
    val out = Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
    // Opaque right to the rim: the icon has to cover the white disc behind it, or the
    // disc's edge shows as a pale ring however well the mask is cut.
    val px = IntArray(sizePx * sizePx)
    out.getPixels(px, 0, sizePx, 0, 0, sizePx, sizePx)
    val cy = sizePx / 2f
    val r2 = cy * cy
    for (y in 0 until sizePx) {
        val dy = y + 0.5f - cy
        for (x in 0 until sizePx) {
            val dx = x + 0.5f - cy
            if (dx * dx + dy * dy <= r2) px[y * sizePx + x] = px[y * sizePx + x] or 0xFF000000.toInt()
        }
    }
    out.setPixels(px, 0, sizePx, 0, 0, sizePx, sizePx)
    return out
}
