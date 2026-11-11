package rip.failed.hydrangea

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

data class AppEntry(
    val label: String,
    val packageName: String,
    val icon: ImageBitmap,
)

/**
 * Process-wide cache. Loading was done per-drawer-open, so every summon paid for
 * every icon decode. PackageManager is also serialised behind a global lock, which
 * is why it showed up as a single spike rather than spreading out.
 */
private val cache = mutableStateOf<List<AppEntry>?>(null)

fun cachedApps(): List<AppEntry>? = cache.value

/**
 * Drop the cache so the next [loadLaunchableApps] rebuilds it. Called when a package is
 * installed, removed or replaced: without this the drawer stays stale until process death.
 */
fun invalidateApps() {
    cache.value = null
}

fun loadLaunchableApps(context: Context): List<AppEntry> {
    cache.value?.let { return it }

    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_DISABLED_COMPONENTS)

    val density = context.resources.displayMetrics.density
    // 48dp is comfortably above the on-screen tile size, so no upscale blur.
    val sizePx = (48 * density).toInt()

    // Resolve and sort the cheap metadata FIRST, then decode icons in sorted order.
    // Previously every icon was rasterised before sorting, so the sort cost sat on top
    // of the decode cost and the first frame had nothing to show.
    val entries = resolved
        .asSequence()
        .filter { it.activityInfo.packageName != context.packageName }
        .distinctBy { it.activityInfo.packageName }
        .mapNotNull { info ->
            runCatching {
                info.loadLabel(pm).toString() to info.activityInfo.packageName
            }.getOrNull()
        }
        .sortedBy { it.first.lowercase() }
        .toList()

    val list = entries.mapNotNull { (label, pkg) ->
        runCatching {
            val icon = pm.getApplicationIcon(pkg).toBitmap(sizePx, sizePx).asImageBitmap()
            AppEntry(label, pkg, icon)
        }.getOrNull()
    }

    cache.value = list
    return list
}
