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
 * Settings gear, bottom-left. Inset from both edges so it clears rounded corners and the
 * gesture area.
 */
fun settingsTarget(size: IntSize, insetPx: Float): Offset =
    Offset(insetPx, size.height - insetPx)

val SettingsTarget = Target(
    id = "settings",
    label = "Settings",
) { size -> settingsTarget(size, 144f) }

/** App drawer, bottom-right. Mirrors the settings gear across the screen. */
val DrawerTarget = Target(
    id = "drawer",
    label = "Drawer",
) { size -> Offset(size.width - 144f, size.height - 144f) }

fun hitTest(ringCenter: Offset, ringRadius: Float, targetCenter: Offset, targetRadius: Float): Boolean {
    val d = (ringCenter - targetCenter).getDistance()
    return d <= ringRadius + targetRadius
}
