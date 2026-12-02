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
            // Summon exactly once: a second start would deliver ACTION_SUMMON again and
            // leave stopSelf() tearing down a service a later request still wanted.
            RingOverlayService.summonRing(this)
            finish()
        } else {
            // No overlay permission: fall back so the user sees why.
            startActivity(android.content.Intent(this, MainActivity::class.java))
            finish()
        }
    }
}
