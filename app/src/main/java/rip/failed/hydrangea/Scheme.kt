package rip.failed.hydrangea

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme

// The palette follows the wallpaper and does not change within a process, but
// dynamicDarkColorScheme queries the system each call. Cache it so the overlay's
// per-frame recompositions and each re-attach do not re-query.
object Scheme {
    private var cached: ColorScheme? = null

    fun dark(context: Context): ColorScheme =
        cached ?: (
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                dynamicDarkColorScheme(context)
            else
                darkColorScheme()
        ).also { cached = it }
}
