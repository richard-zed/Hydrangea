package rip.failed.hydrangea

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Hosts the single full-screen overlay window. The window is touchable across its
 * whole area: taps inside the ring belong to the ring, taps outside dismiss.
 */
class RingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var root: OverlayHost? = null
    private var barView: HomeBarView? = null

    private val warm = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // The drawer's app list is cached process-wide, so an install or uninstall would stay
    // invisible until the process died. Rebuild on any package change.
    private val packageReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            invalidateApps()
            warm.launch { runCatching { loadLaunchableApps(applicationContext) } }
        }
    }

    private fun registerPackageReceiver() {
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(packageReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(packageReceiver, filter)
            }
        }.onFailure { android.util.Log.e(TAG, "package receiver failed", it) }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        startForeground(NOTIFICATION_ID, buildNotification())
        // Warm the app list before anyone asks for it. Doing this on ring attach still
        // meant the first summon paid the full decode cost with the drawer visible.
        warm.launch { runCatching { loadLaunchableApps(applicationContext) } }
        registerPackageReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> startBar()
            ACTION_SUMMON -> {
                startBar()
                attach()
            }
            ACTION_HIDE -> {
                detach()
                stopBar()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun barParams(): WindowManager.LayoutParams {
        // Thin strip hugging the bottom edge. Height is deliberately small: the grab area is
        // the strip, and anything taller eats into keyboards and app content.
        // 6dp: the thinnest strip that still registers reliably. The drawn pill inside
        // is a hairline, so nothing visible fills this height.
        val barHeight = (6 * resources.displayMetrics.density).toInt()
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            barHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // NOT_FOCUSABLE so it never steals keyboard focus. Not NOT_TOUCHABLE: it has to
            // hear the tap, and that is the whole question this PoC answers.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            // With BOTTOM gravity a POSITIVE y lifts the window; negative pushes it off
            // screen. Lift by the strip's dead margin so the centred pill lands on the edge.
            y = ((barHeight - (2.5f * resources.displayMetrics.density).toInt()) / 2)
        }
    }

    private fun startBar() {
        if (barView != null) return
        val bar = HomeBarView(this) { attach() }
        barView = bar
        runCatching { windowManager.addView(bar, barParams()) }
            .onFailure { android.util.Log.e(TAG, "bar addView failed", it) }
    }

    private fun stopBar() {
        barView?.let { runCatching { windowManager.removeView(it) } }
        barView = null
    }

    private fun attach() {
        // Without this, every assistant invocation stacks another full-screen window.
        if (root != null) return
        if (!android.provider.Settings.canDrawOverlays(this)) return

        android.util.Log.i(TAG, "attach: canDraw=${android.provider.Settings.canDrawOverlays(this)}")
        val view = ComposeView(this).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setContent {
                RingOverlay(
                    onDismiss = ::hideFromOverlay,
                    onSettings = ::openSettings,
                    // Placeholder drawer lives inside the overlay for now.
                    onDrawer = {},
                )
            }
        }
        val container = OverlayHost(this).apply {
            // Defensive: the theme carries a windowBackground that shows for one frame
            // before Compose draws, which reads as a white flash.
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            addView(view)
        }
        root = container
        isShowing = true

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Draw into the notch/status bar area so the scrim is truly full-bleed.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            windowManager.addView(container, params)
            android.util.Log.i(TAG, "attach: addView ok")
            container.post {
                android.util.Log.i(TAG, "attach: size=${container.width}x${container.height} child=${container.childCount}")
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "attach: addView failed", t)
        }
    }

    private fun detach() {
        val view = root ?: return
        root = null
        isShowing = false
        // removeViewImmediate detaches synchronously and the framework cancels the touch
        // stream itself. Dispatching a synthetic ACTION_CANCEL by hand re-enters the
        // recogniser that is still on the stack, which deadlocks the main thread.
        runCatching { windowManager.removeViewImmediate(view) }
            .onFailure { android.util.Log.e(TAG, "detach: removeView failed", it) }
        runCatching { view.destroy() }
    }

    /**
     * Dismiss first, then open the app's own setup screen. A TYPE_APPLICATION_OVERLAY window
     * keeps drawing on top otherwise, and the touchable scrim would swallow its taps.
     */
    private fun openSettings() {
        detach()
        val intent = android.content.Intent(this, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
            .onFailure { android.util.Log.e(TAG, "openSettings failed", it) }
    }

    // Dismissing the ring must NOT kill the bar — the bar is the way back in.
    private fun hideFromOverlay() {
        detach()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(packageReceiver) }
        warm.cancel()
        detach()
        stopBar()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Ring", NotificationManager.IMPORTANCE_MIN)
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("Hydrangea")
            .setContentText("Ring active")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    companion object {
        @Volatile
        var isShowing: Boolean = false
            private set

        private const val TAG = "Hydrangea"
        private const val CHANNEL_ID = "ring"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_SHOW = "rip.failed.hydrangea.SHOW"
        private const val ACTION_HIDE = "rip.failed.hydrangea.HIDE"
        private const val ACTION_SUMMON = "rip.failed.hydrangea.SUMMON"

        fun show(context: Context) = send(context, ACTION_SHOW)
        fun summonRing(context: Context) = send(context, ACTION_SUMMON)
        fun hide(context: Context) = send(context, ACTION_HIDE)

        private fun send(context: Context, action: String) {
            if (!android.provider.Settings.canDrawOverlays(context)) return
            val intent = Intent(context, RingOverlayService::class.java).setAction(action)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
