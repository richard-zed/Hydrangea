package rip.failed.hydrangea

import android.app.Activity
import android.os.Bundle

/**
 * Assistant entry point. The long-press gesture launches an Activity, not an overlay, so this
 * exists only to hand off and finish. It attaches nothing itself.
 */
class AssistActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.provider.Settings.canDrawOverlays(this)) {
            // show() brings up the bar; the ring is summoned by tapping it. Launching the
            // ring directly here would leave no way back once it is dismissed.
            RingOverlayService.summonRing(this)
            RingOverlayService.summonRing(this)
            finish()
        } else {
            // No overlay permission: fall back so the user sees why.
            startActivity(android.content.Intent(this, MainActivity::class.java))
            finish()
        }
    }
}
