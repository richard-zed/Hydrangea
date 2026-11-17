package rip.failed.hydrangea

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * The launcher entry point. Being the default home screen is the only way to receive the
 * home gesture, so this exists purely to route it.
 *
 * Cycle: first home press summons the ring; a second press while the ring is up opens the
 * app drawer. There is no separate home surface yet, so there is no third state.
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
        if (!android.provider.Settings.canDrawOverlays(this)) {
            startActivity(Intent(this, SettingsActivity::class.java))
            // Nothing here can draw, so there is no reason to stay resumed. Finishing is
            // safe on this path: the next press relaunches rather than needing onNewIntent.
            finish()
            return
        }
        // isShowing means "an overlay window exists". When the service has been killed
        // there is nothing to open a drawer on, so fall back to summoning rather than
        // swallowing the press and leaving the user on a dead screen.
        if (RingOverlayService.isShowing) {
            RingOverlayService.openDrawer(this)
        } else {
            RingOverlayService.summonRing(this)
        }
    }
}
