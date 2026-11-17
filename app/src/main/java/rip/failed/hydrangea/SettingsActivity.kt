package rip.failed.hydrangea

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class SettingsActivity : ComponentActivity() {

    private var overlayOk by mutableStateOf(false)
    private var notifOk by mutableStateOf(false)
    private var isDefaultHome by mutableStateOf(false)
    private var usageOk by mutableStateOf(false)
    private var assistantOk by mutableStateOf(false)

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refresh()
        setContent {
            MaterialTheme(
                colorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val ctx = LocalContext.current
                    if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx)
                    else dynamicLightColorScheme(ctx)
                } else if (isSystemInDarkTheme()) {
                    darkColorScheme()
                } else {
                    lightColorScheme()
                },
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Onboarding(
                        overlayOk = overlayOk,
                        notifOk = notifOk,
                        onOpenOverlay = {
                            startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName"),
                                )
                            )
                        },
                        isDefaultHome = isDefaultHome,
                        onPickHome = ::pickHome,
                        usageOk = usageOk,
                        onOpenUsage = { LastApp.requestUsageAccess(this) },
                        onRequestNotif = ::requestNotifications,
                        assistantOk = assistantOk,
                        onOpenAssistant = ::requestAssistantRole,
                        onShowRing = { RingOverlayService.summonRing(this) },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        overlayOk = Settings.canDrawOverlays(this)
        isDefaultHome = defaultHomePackage() == packageName
        usageOk = LastApp.hasUsageAccess(this)
        assistantOk = hasAssistantRole()
        notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /** The current default HOME handler, or null when the system has none (unlocked). */
    private fun defaultHomePackage(): String? {
        val filter = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(filter, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }

    // There is no API to claim the home role directly; the chooser is the only path.
    private fun pickHome() {
        runCatching {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            refresh()
        }
    }

    // There is no API to claim the assistant role. This deep-link is the only path; the
    // exact activity is not public, so fall back through several known screens.
    /** Whether we already hold the assistant role. */
    private fun hasAssistantRole(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Pre-Q the role concept does not exist; fall back to "an assist handler exists".
            packageManager.resolveActivity(
                Intent(Intent.ACTION_ASSIST),
                PackageManager.MATCH_DEFAULT_ONLY,
            )?.activityInfo?.packageName == packageName
        } else {
            val rm = getSystemService(RoleManager::class.java) ?: return false
            rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        }
    }.getOrDefault(false)

    /**
     * Asks the system to make us the assistant. The role dialog is the only sanctioned path --
     * Settings has no stable deep link for the assistant picker.
     */
    private fun requestAssistantRole() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        val rm = getSystemService(RoleManager::class.java)
        if (rm != null &&
            rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
            !rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        ) {
            runCatching {
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT), REQ_ASSISTANT)
            }
            return
        }
        runCatching {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

@Composable
private fun Onboarding(
    overlayOk: Boolean,
    notifOk: Boolean,
    onOpenOverlay: () -> Unit,
    isDefaultHome: Boolean,
    onPickHome: () -> Unit,
    onRequestNotif: () -> Unit,
    usageOk: Boolean,
    onOpenUsage: () -> Unit,
    assistantOk: Boolean,
    onOpenAssistant: () -> Unit,
    onShowRing: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Hydrangea", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "A ring at home. Set Hydrangea as your home screen, then press home to summon.",
            style = MaterialTheme.typography.bodyMedium,
        )

        GrantCard(
            title = "Display over other apps",
            body = "Required. Without it the ring and handle cannot be drawn on top of other apps.",
            granted = overlayOk,
            actionLabel = "Open settings",
            onAction = onOpenOverlay,
        )

        GrantCard(
            title = "Notifications",
            body = "Optional. The ring runs as a foreground service, and its notification must be visible.",
            granted = notifOk,
            actionLabel = "Allow",
            onAction = onRequestNotif,
        )

        GrantCard(
            title = "Set as home screen",
            body = "Required. Home press is the only way to summon the ring, and only the " +
                "default home screen receives it. Press once for the ring, twice for the drawer.",
            granted = isDefaultHome,
            actionLabel = "Choose default",
            onAction = onPickHome,
        )

        GrantCard(
            title = "Usage access",
            body = "Optional. Lets a home press put the app you were just using back on " +
                "screen before the ring draws, instead of leaving you on a blank home. " +
                "Without it the ring still opens, just over nothing.",
            granted = usageOk,
            actionLabel = "Open settings",
            onAction = onOpenUsage,
        )

        GrantCard(
            title = "Digital assistant",
            body = "Optional. Assign Hydrangea as the assistant so a long-press summons the ring. " +
                "This replaces your current assistant.",
            granted = assistantOk,
            actionLabel = "Open assistant settings",
            onAction = onOpenAssistant,
            showStatus = false,
        )

        Button(
            onClick = onShowRing,
            enabled = overlayOk,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (overlayOk) "Summon ring" else "Grant overlay access first") }
    }
}

@Composable
private fun GrantCard(
    title: String,
    body: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    showStatus: Boolean = true,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (showStatus) {
                    Text(
                        if (granted) "Granted" else "Not granted",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (granted) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                    )
                }
            }
            Text(body, style = MaterialTheme.typography.bodySmall)
            if (!granted) {
                OutlinedButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ASSISTANT) refresh()
    }

    private companion object {
        const val REQ_ASSISTANT = 4001
    }
}
