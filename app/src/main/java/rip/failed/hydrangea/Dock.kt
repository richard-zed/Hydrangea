package rip.failed.hydrangea

import android.content.Context
import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Dock slots: three interleaved rings of six around the gesture ring. Positions are
 * pure geometry so the overlay and the hit test always agree.
 */
object Dock {
    // Three rings of six, 1.10R apart, alternating 0 and 30 degree offsets so each ring's
    // slots sit between the previous ring's. Interleaving is what lets the rings sit this
    // close: offsetting both outer rings by 30 degrees put slots almost on top of each
    // other (0.90R nearest-neighbour) instead of between.
    private const val RING_INNER = 2.24f
    private const val RING_STEP = 1.10f
    private const val RING_COUNT = 3
    // RING_INNER clears the gesture circle: the inner icons' edges sit outside its radius.
    private const val SLOT_R = 0.76f
    private const val HIT_SCALE = 1.02f

    const val SLOTS = 6 * RING_COUNT

    /** Slot radius as a multiple of the gesture ring's radius. */
    fun slotRadius(ringRadius: Float) = ringRadius * SLOT_R

    /**
     * Slot positions: three rings of six. Ring 0 is the primaries; odd rings are rotated
     * half a slot so they interleave with their neighbour.
     */
    fun positions(c: Offset, ringRadius: Float): List<Offset> {
        val out = ArrayList<Offset>(SLOTS)
        repeat(RING_COUNT) { ring ->
            val d = ringRadius * (RING_INNER + ring * RING_STEP)
            val base = if (ring % 2 == 0) 0.0 else PI / 6
            repeat(6) { i ->
                val a = -PI / 2 + base + i * 2 * PI / 6
                out += Offset(c.x + cos(a).toFloat() * d, c.y + sin(a).toFloat() * d)
            }
        }
        return out
    }

    /**
     * Index of the slot containing [p], or null. [anchor] is where the slots sit.
     * The touch radius is inflated well past the drawn one: a slot drawn at ~0.82R is
     * awkward to hit with a fingertip, but growing the visual would crowd the layout.
     */
    fun hit(p: Offset, anchor: Offset, ringRadius: Float): Int? {
        val r = slotRadius(ringRadius) * HIT_SCALE
        val rSq = r * r
        // Same geometry as positions(), computed in place: this runs once per motion
        // event, and building an 18-entry list each time was the hot allocation.
        var index = 0
        repeat(RING_COUNT) { ring ->
            val d = ringRadius * (RING_INNER + ring * RING_STEP)
            val base = if (ring % 2 == 0) 0.0 else PI / 6
            repeat(6) { i ->
                val a = -PI / 2 + base + i * 2 * PI / 6
                val dx = anchor.x + cos(a).toFloat() * d - p.x
                val dy = anchor.y + sin(a).toFloat() * d - p.y
                if (dx * dx + dy * dy <= rSq) return index
                index++
            }
        }
        return null
    }

    /**
     * Persisted slot contents, keyed by slot index -> package name. Entries whose package
     * no longer resolves are dropped and the cleaned map is written back, so an
     * uninstalled app does not leave a slot that draws a blank disc forever.
     */
    fun load(ctx: Context): Map<Int, String> {
        val prefs = ctx.getSharedPreferences("dock", Context.MODE_PRIVATE)
        val raw = prefs.all.mapNotNull { (k, v) ->
            val i = k.toIntOrNull()
            if (i != null && i in 0 until SLOTS && v is String) i to v else null
        }.toMap()
        val live = raw.filterValues { pkg ->
            runCatching { ctx.packageManager.getApplicationInfo(pkg, 0) }.isSuccess
        }
        if (live.size != raw.size) save(ctx, live)
        return live
    }

    fun save(ctx: Context, slots: Map<Int, String>) {
        val prefs = ctx.getSharedPreferences("dock", Context.MODE_PRIVATE)
        prefs.edit().apply {
            clear()
            slots.forEach { (i, pkg) -> putString(i.toString(), pkg) }
        }.apply()
    }
}
