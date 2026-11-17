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
 * A launcher cannot draw over the app it displaced -- pressing home backgrounds that app -- so
 * "overlay in place" has to mean "put the app back, then draw". Relaunching is a fresh start for
 * that app; its scroll position and in-app state are gone. A heuristic, not a real overlay.
 */
object LastApp {

    /** Whether the user granted usage access. Required; without it both queries come back empty. */
    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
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
     * The package foregrounded just before us, or null.
     *
     * Tries events first (precise, but flaky for the very last transition) then falls back to
     * aggregated stats, which lag slightly but survive the gap. Launchers and our own package
     * are skipped so pressing home twice does not bounce back into Hydrangea.
     */
    fun previousPackage(context: Context, lookbackMs: Long): String? {
        if (!hasUsageAccess(context)) return null
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val launchers = launcherPackages(context)
        fromEvents(usm, context.packageName, now - lookbackMs, now, launchers)?.let { return it }
        return fromStats(usm, context.packageName, now - lookbackMs, now, launchers)
    }

    private fun fromEvents(
        usm: UsageStatsManager,
        self: String,
        from: Long,
        to: Long,
        launchers: Set<String>,
    ): String? {
        val events = usm.queryEvents(from, to) ?: return null
        val event = UsageEvents.Event()
        var best: Pair<Long, String>? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val resumed = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            if (!resumed) continue
            val pkg = event.packageName ?: continue
            if (pkg == self || pkg in launchers) continue
            val ts = event.timeStamp
            if (best == null || ts > best.first) best = ts to pkg
        }
        return best?.second
    }

    private fun fromStats(
        usm: UsageStatsManager,
        self: String,
        from: Long,
        to: Long,
        launchers: Set<String>,
    ): String? =
        usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, from, to)
            ?.filter { it.packageName != self && it.lastTimeUsed > 0 && it.packageName !in launchers }
            ?.maxByOrNull { it.lastTimeUsed }
            ?.packageName

    /**
     * Every installed launcher. A launcher resumes on each home press, so treating one as
     * "the previous app" bounces the user straight back into a home screen.
     */
    private fun launcherPackages(context: Context): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager
            .queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName }
            .toSet()
    }

    /** Fires the package's launcher intent. */
    fun relaunch(context: Context, pkg: String): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
        )
        return runCatching { context.startActivity(launch) }.isSuccess
    }
}
