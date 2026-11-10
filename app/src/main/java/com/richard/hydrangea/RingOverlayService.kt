package com.richard.hydrangea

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
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat

/**
 * Hosts the single full-screen overlay window. The window is touchable across its
 * whole area: taps inside the ring belong to the ring, taps outside dismiss.
 */
class RingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var root: FrameLayout? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> if (root == null) attach()
            ACTION_HIDE -> {
                detach()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun attach() {
        if (!android.provider.Settings.canDrawOverlays(this)) return

        val view = ComposeView(this).apply {
            setContent { RingOverlay(onDismiss = ::hideFromOverlay) }
        }
        val container = FrameLayout(this).apply { addView(view) }
        root = container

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

        windowManager.addView(container, params)
    }

    private fun detach() {
        root?.let {
            runCatching { windowManager.removeView(it) }
            root = null
        }
    }

    private fun hideFromOverlay() {
        detach()
        stopSelf()
    }

    override fun onDestroy() {
        detach()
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
        private const val CHANNEL_ID = "ring"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_SHOW = "com.richard.hydrangea.SHOW"
        private const val ACTION_HIDE = "com.richard.hydrangea.HIDE"

        fun show(context: Context) = send(context, ACTION_SHOW)
        fun hide(context: Context) = send(context, ACTION_HIDE)

        private fun send(context: Context, action: String) {
            if (!android.provider.Settings.canDrawOverlays(context)) return
            val intent = Intent(context, RingOverlayService::class.java).setAction(action)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
