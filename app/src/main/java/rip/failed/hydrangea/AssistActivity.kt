package rip.failed.hydrangea

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Assistant entry point. The assist gesture launches an Activity rather than an overlay, so this
 * exists only to attach the ring and hand back.
 *
 * It is reachable two ways: the legacy ACTION_ASSIST intent (still used by some launchers and by
 * the gesture when this package holds the assistant role) and the assistant role itself, which is
 * what modern Android actually routes the long-press through.
 */
class AssistActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.provider.Settings.canDrawOverlays(this)) {
            RingOverlayService.summonRing(this)
            finish()
        } else {
            // No overlay permission: fall back so the user sees why.
            startActivity(Intent(this, SettingsActivity::class.java))
            finish()
        }
    }
}
