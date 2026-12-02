package rip.failed.hydrangea

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

/**
 * A destination the ring can be released onto. Targets live at fixed screen positions;
 * the ring hits one by overlap between the ring's circle and the target's.
 */
data class Target(
    val id: String,
    val label: String,
    val position: (IntSize) -> Offset,
)

/**
 * How far a target sits in from the screen edges. A fraction of the smaller side, not a
 * pixel count: 144px landed at a different size on every density.
 */
private const val TARGET_INSET = 0.20f

private fun insetOf(size: IntSize) = minOf(size.width, size.height) * TARGET_INSET

/**
 * Settings gear, bottom-left. Inset from both edges so it clears rounded corners and the
 * gesture area.
 */
fun settingsTarget(size: IntSize): Offset {
    val inset = insetOf(size)
    return Offset(inset, size.height - inset)
}

val SettingsTarget = Target(
    id = "settings",
    label = "Settings",
) { size -> settingsTarget(size) }

/** App drawer, bottom-right. Mirrors the settings gear across the screen. */
val DrawerTarget = Target(
    id = "drawer",
    label = "Drawer",
) { size ->
    val inset = insetOf(size)
    Offset(size.width - inset, size.height - inset)
}

fun hitTest(ringCenter: Offset, ringRadius: Float, targetCenter: Offset, targetRadius: Float): Boolean {
    val d = (ringCenter - targetCenter).getDistance()
    return d <= ringRadius + targetRadius
}
