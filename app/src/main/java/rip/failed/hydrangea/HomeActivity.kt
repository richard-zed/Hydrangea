package rip.failed.hydrangea

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * The launcher entry point. Being the default home screen is the only way to receive the
 * home gesture, so this exists purely to route it.
 *
 * Cycle: first home press relaunches the app you were just in and draws the ring over it;
 * a second press while the ring is up opens the app drawer. There is no home surface;
 * nothing here draws anything.
 *
 * It does NOT finish: with singleTask, a repeated home press has to arrive at a live
 * instance via onNewIntent. Finishing in onCreate destroyed the instance and every press
 * just relaunched from scratch, so the second press looked identical to the first.
 */
class HomeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleHomePress()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleHomePress()
    }

    private fun handleHomePress() {
        // Already have a ring up: the second press means "drawer", not "go back".
        if (RingOverlayService.isShowing) {
            RingOverlayService.openDrawer(this)
            return
        }
        if (!android.provider.Settings.canDrawOverlays(this)) {
            startActivity(Intent(this, SettingsActivity::class.java))
            // Nothing here can draw, so there is no reason to stay resumed. Finishing is
            // safe on this path: the next press relaunches rather than needing onNewIntent.
            finish()
            return
        }
        // We are home now and the app we displaced is backgrounded. Put it back before the
        // ring draws, so the overlay appears over the user's app rather than over nothing.
        if (LastApp.hasUsageAccess(this)) {
            val previous = LastApp.previousPackage(this, System.currentTimeMillis() - LOOKBACK_MS)
            if (previous != null && LastApp.relaunch(this, previous)) {
                RingOverlayService.summonRing(this)
                return
            }
        }
        RingOverlayService.summonRing(this)
    }

    private companion object {
        /** Long enough to cover the home transition, short enough to not pick a stale app. */
        const val LOOKBACK_MS = 10_000L
    }
}
