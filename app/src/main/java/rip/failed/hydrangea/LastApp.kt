package rip.failed.hydrangea

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings

/**
 * Resolves and relaunches whichever app was foregrounded immediately before the home press.
 *
 * This exists because a launcher cannot draw over the app it just displaced: pressing home
 * backgrounds that app, so "the overlay in place" has to mean "put the app back, then draw".
 * Relaunching is a fresh start for that app -- its scroll position and in-app state are gone.
 * It is a heuristic, not a replacement for a real overlay mechanism.
 */
object LastApp {

    /** Whether the user granted usage access. Required; without it UsageEvents is empty. */
    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        // unsafeCheckOpNoThrow is API 29+; checkOpNoThrow is the older, now-deprecated form.
        val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun requestUsageAccess(context: Context) {
        runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
    }

    /**
     * The package that was in the foreground just before us, or null if there is none.
     *
     * Scans backwards from [since] because UsageEvents returns a chronological stream and we
     * want the most recent RESUMED activity. Activities we own are skipped, as are launchers,
     * so that pressing home twice in a row does not bounce back into Hydrangea.
     */
    fun previousPackage(context: Context, since: Long): String? {
        if (!hasUsageAccess(context)) return null
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val events = usm.queryEvents(since, System.currentTimeMillis()) ?: return null
        val event = UsageEvents.Event()
        var best: Pair<Long, String>? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != UsageEvents.Event.ACTIVITY_RESUMED) continue
            val pkg = event.packageName ?: continue
            if (pkg == context.packageName) continue
            val ts = event.timeStamp
            if (best == null || ts > best.first) best = ts to pkg
        }
        return best?.second
    }

    /**
     * Fires the package's launcher intent, then optionally [then] once it is on its way.
     *
     * The caller draws the ring AFTER this so the overlay lands on top of the restored app
     * rather than over the home screen it is replacing.
     */
    fun relaunch(context: Context, pkg: String): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
        )
        return runCatching { context.startActivity(launch) }.isSuccess
    }
}
