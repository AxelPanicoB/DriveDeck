package dev.caraalink.ui

import androidx.compose.ui.graphics.Color
import dev.caraalink.ui.theme.Dash
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.caraalink.R
import dev.caraalink.aa.AndroidAutoServer
import dev.caraalink.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private val SETUP_PERMISSIONS = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    add(Manifest.permission.RECORD_AUDIO)
    // Optional: lets the app answer the car's BT_ADDR and connect its Bluetooth audio, like QDLink.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
}.toTypedArray()

private fun Context.granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

fun permissionsGranted(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        (context.granted(Manifest.permission.ACCESS_COARSE_LOCATION) || context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) &&
        context.granted(Manifest.permission.RECORD_AUDIO)

private fun progress(context: Context, serverRunning: Boolean) = SetupProgress(
    permissionsGranted = permissionsGranted(context),
    devModeConfirmed = AppSettings.devModeConfirmed(context),
    serverRunning = serverRunning,
    carConnectedOnce = AppSettings.carConnectedOnce(context),
)

/** DriveDeck mode (Android 11+): its own car screen, so the steps are about our helper, not Android Auto. */
fun driveDeckSetup(context: Context): Boolean =
    AppSettings.carApps(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

private fun devOptionsOn(context: Context): Boolean =
    Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

private fun batteryFree(context: Context): Boolean =
    context.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) != false

/**
 * DriveDeck's steps, 1..8, or 9 when all are done. A running helper proves the ones before it.
 * [touchBlocked]: the phone refuses the helper's touches (Xiaomi), so step 7 asks for our accessibility service.
 */
private fun driveDeckStep(context: Context, helperRunning: Boolean, touchBlocked: Boolean = false): Int = when {
    !permissionsGranted(context) -> 1
    !batteryFree(context) && !AppSettings.batterySkipped(context) -> 2
    !dev.caraalink.service.NowPlaying.hasAccess(context) && !AppSettings.musicSkipped(context) -> 3
    helperRunning -> when {
        // Off because DriveDeck turned it off away from the car still counts as set up.
        touchBlocked && !dev.caraalink.service.CarTouchService.enabled(context) &&
            !dev.caraalink.service.TouchGuard.isOff(context) -> 7
        AppSettings.carConnectedOnce(context) -> 9
        else -> 8
    }
    !devOptionsOn(context) -> 4
    !dev.caraalink.shell.CarShell.isPaired(context) -> 5
    else -> 6
}

private fun samsung() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

private fun xiaomi() = Build.MANUFACTURER.equals("xiaomi", ignoreCase = true)

private fun colorOs() = Build.MANUFACTURER.lowercase() in setOf("oppo", "realme", "oneplus")

private fun usbDebuggingOn(context: Context): Boolean =
    Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1

/** Xiaomi's "Autostart" list; the app's info page (which has the switch on HyperOS) when that screen is missing. */
private fun openAutostart(context: Context) {
    val list = Intent().setComponent(android.content.ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
    if (!context.open(list)) {
        context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    }
}

private fun Context.open(intent: Intent) = runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

@Composable
fun SetupScreen(onDone: () -> Unit, onOpenNearby: () -> Unit) {
    val context = LocalContext.current
    var driveDeck by remember { mutableStateOf(driveDeckSetup(context)) }
    val canDriveDeck = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    if (driveDeck) {
        DriveDeckSetup(onDone, onUseAa = {
            AppSettings.setCarApps(context, false)
            driveDeck = false
        })
    } else {
        val back = if (canDriveDeck) ({
            AppSettings.setCarApps(context, true)
            driveDeck = true
        }) else null
        // The phone's Back button goes back to the DriveDeck steps too, instead of leaving the app.
        androidx.activity.compose.BackHandler(enabled = back != null) { back?.invoke() }
        AaSetup(onDone, onOpenNearby, onUseDriveDeck = back)
    }
}

@Composable
private fun DriveDeckSetup(onDone: () -> Unit, onUseAa: () -> Unit) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(driveDeckStep(context, helperRunning = false)) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var startError by remember { mutableStateOf<String?>(null) }
    /** Whether the phone refuses the helper's touches; asked once the helper runs, null until then. */
    var touchBlocked by remember { mutableStateOf<Boolean?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            SetupReturn.stop(context)
            while (true) {
                val running = withContext(Dispatchers.IO) { dev.caraalink.shell.CarShell.isRunning(context) }
                if (running && touchBlocked == null) {
                    touchBlocked = withContext(Dispatchers.IO) { dev.caraalink.shell.CarShell.touchAllowed(context) }?.not()
                }
                step = driveDeckStep(context, running, touchBlocked == true)
                if (step == 9) {
                    AppSettings.setSetupComplete(context, true)
                    onDone()
                    return@repeatOnLifecycle
                }
                delay(2_000)
            }
        }
    }
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        requested = true
    }
    val startHelper = {
        if (!starting) {
            starting = true
            startError = null
            scope.launch {
                val result = withContext(Dispatchers.IO) { dev.caraalink.shell.CarShell.start(context) }
                starting = false
                if (result.isFailure) startError = context.getString(R.string.car_apps_start_failed, result.exceptionOrNull()?.message ?: "?")
            }
        }
    }

    Surface(Modifier.fillMaxSize().dashGlow(Dash.GlowIdle), color = Color.Transparent, contentColor = Dash.Text) {
        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())) {
            BrandBar()
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text(stringResource(R.string.dd_setup_title), style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.dd_setup_subtitle), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(20.dp))

                StepCard(1, step, R.string.dd_setup_perm_title, R.string.dd_setup_perm_body) {
                    GlowButton(stringResource(R.string.setup_perm_button), {
                        if (requested) {
                            SetupReturn.watch(context, "permissions", ::permissionsGranted)
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } else {
                            askPermissions.launch(SETUP_PERMISSIONS)
                        }
                    })
                }
                StepCard(2, step, R.string.dd_setup_battery_title, R.string.dd_setup_battery_body) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        GlowButton(stringResource(R.string.dd_setup_battery_button), {
                            @android.annotation.SuppressLint("BatteryLife")
                            val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                            runCatching { context.startActivity(ask) }
                                .onFailure { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                        })
                        TextButton(onClick = {
                            AppSettings.setBatterySkipped(context)
                            step = driveDeckStep(context, helperRunning = false)
                        }) { Text(stringResource(R.string.dd_setup_skip)) }
                    }
                }
                StepCard(3, step, R.string.dd_setup_music_title, R.string.dd_setup_music_body) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        GlowButton(stringResource(R.string.dd_setup_music_button), {
                            SetupReturn.watch(context, "notification access") { dev.caraalink.service.NowPlaying.hasAccess(it) }
                            val me = dev.caraalink.service.NowPlaying.component(context)
                            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, me.flattenToString())
                            runCatching { context.startActivity(detail) }
                                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }
                        })
                        TextButton(onClick = {
                            AppSettings.setMusicSkipped(context)
                            step = driveDeckStep(context, helperRunning = false)
                        }) { Text(stringResource(R.string.dd_setup_skip)) }
                    }
                }
                StepCard(4, step, R.string.dd_setup_dev_title, R.string.dd_setup_dev_body) {
                    GlowButton(stringResource(R.string.dd_setup_dev_button), {
                        SetupReturn.watch(context, "developer options", ::devOptionsOn)
                        runCatching { context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
                    })
                }
                StepCard(5, step, R.string.dd_setup_pair_title, R.string.dd_setup_pair_body) {
                    Column {
                        // Samsung's Auto Blocker turns debugging off and greys it out.
                        if (samsung()) {
                            Text(stringResource(R.string.dd_setup_samsung_blocker), style = MaterialTheme.typography.bodySmall, color = Dash.Amber)
                            Spacer(Modifier.height(8.dp))
                        }
                        // ColorOS refuses the helper's permission grants unless permission monitoring is off.
                        if (colorOs()) {
                            Text(stringResource(R.string.dd_setup_coloros_monitoring), style = MaterialTheme.typography.bodySmall, color = Dash.Amber)
                            Spacer(Modifier.height(8.dp))
                        }
                        GlowButton(stringResource(R.string.dd_setup_pair_button), {
                            SetupReturn.watch(context, "pairing") { dev.caraalink.shell.CarShell.isPaired(it) }
                            dev.caraalink.shell.CarShellPairing.begin(context)
                        })
                    }
                }
                StepCard(6, step, R.string.dd_setup_start_title, R.string.dd_setup_start_body) {
                    Column {
                        if (dev.caraalink.shell.CarShell.needsLocal(context)) {
                            Text(stringResource(if (android.os.Build.VERSION.SDK_INT == android.os.Build.VERSION_CODES.R) R.string.dd_setup_start_android11 else R.string.dd_setup_start_usb), style = MaterialTheme.typography.bodySmall, color = Dash.Amber)
                            Spacer(Modifier.height(8.dp))
                        } else {
                            // Wireless debugging needs Wi-Fi; by cable in the car there's none, unless USB debugging is on before starting.
                            Text(stringResource(R.string.dd_setup_start_cable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = {
                                SetupReturn.watch(context, "usb debugging", ::usbDebuggingOn)
                                context.open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                            }) {
                                Text(stringResource(R.string.dd_setup_start_cable_button))
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        GlowButton(stringResource(if (starting) R.string.settings_car_apps_starting else R.string.settings_car_apps_start), startHelper)
                        startError?.let {
                            Spacer(Modifier.height(8.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            Text(stringResource(R.string.dd_setup_start_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (touchBlocked == true) {
                    StepCard(7, step, R.string.dd_setup_touch_title, R.string.dd_setup_touch_body) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            GlowButton(stringResource(R.string.dd_setup_touch_button), {
                                SetupReturn.watch(context, "accessibility") { dev.caraalink.service.CarTouchService.enabled(it) }
                                context.open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            })
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.dd_setup_touch_restricted), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = {
                                context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                            }) { Text(stringResource(R.string.dd_setup_touch_app_info)) }
                        }
                    }
                }
                StepCard(
                    if (touchBlocked == true) 8 else 7, if (touchBlocked == true || step < 7) step else step - 1,
                    R.string.dd_setup_car_title, R.string.dd_setup_car_body,
                    // Xiaomi keeps apps from starting after a restart unless allowed: then DriveDeck can't bring the car apps back by itself.
                    action = if (!xiaomi()) null else ({
                        Column {
                            Text(stringResource(R.string.dd_setup_autostart), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { openAutostart(context) }) { Text(stringResource(R.string.dd_setup_autostart_button)) }
                        }
                    }),
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        TextButton(onClick = onUseAa) { Text(stringResource(R.string.dd_setup_use_aa)) }
                        SendLogsLink()
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** The Android Auto steps: phones older than Android 11, or drivers who chose Android Auto. */
@Composable
private fun AaSetup(onDone: () -> Unit, onOpenNearby: () -> Unit, onUseDriveDeck: (() -> Unit)? = null) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(progress(context, serverRunning = false).currentStep()) }
    var requested by rememberSaveable { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    // Re-check everything while visible: permissions change in system settings, the server in Android Auto.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val running = withContext(Dispatchers.IO) { AndroidAutoServer.isRunning() }
                step = progress(context, running).currentStep()
                if (step == 5) {
                    AppSettings.setSetupComplete(context, true)
                    onDone()
                    return@repeatOnLifecycle
                }
                delay(2_000)
            }
        }
    }
    // The resume after the dialog re-runs the check above; this only marks that we asked.
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        requested = true
    }

    Surface(Modifier.fillMaxSize().dashGlow(Dash.GlowIdle), color = Color.Transparent, contentColor = Dash.Text) {
        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())) {
            BrandBar()
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.setup_subtitle), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(20.dp))

                StepCard(1, step, R.string.setup_perm_title, R.string.setup_perm_body) {
                    GlowButton(stringResource(R.string.setup_perm_button), {
                        if (requested) {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } else {
                            askPermissions.launch(SETUP_PERMISSIONS)
                        }
                    })
                }
                StepCard(2, step, R.string.setup_dev_title, R.string.setup_dev_body) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        GlowButton(stringResource(R.string.open_aa), { AndroidAutoServer.openSettings(context) })
                        TextButton(onClick = {
                            AppSettings.setDevModeConfirmed(context, true)
                            step = 3
                        }) { Text(stringResource(R.string.setup_dev_done)) }
                    }
                }
                StepCard(3, step, R.string.setup_server_title, R.string.setup_server_body) {
                    Column {
                        MenuHint(stringResource(R.string.menu_start_server))
                        Spacer(Modifier.height(12.dp))
                        GlowButton(stringResource(R.string.open_aa), { AndroidAutoServer.openSettings(context) })
                    }
                }
                StepCard(4, step, R.string.setup_car_title, R.string.setup_car_body) {
                    TextButton(onClick = onOpenNearby) { Text(stringResource(R.string.home_connect_wireless)) }
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        onUseDriveDeck?.let { TextButton(onClick = it) { Text(stringResource(R.string.dd_setup_back_to_dd)) } }
                        SendLogsLink()
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** One checklist row: ticked when [number] < [current], highlighted with its action when it is [current]. */
@Composable
private fun StepCard(number: Int, current: Int, title: Int, body: Int, action: (@Composable () -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val done = number < current
    val active = number == current
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        colors = CardDefaults.cardColors(containerColor = if (active) colors.surfaceContainerHigh else colors.surfaceContainerLow),
        border = if (active) BorderStroke(1.5.dp, colors.primary) else null,
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(32.dp).background(
                    when {
                        done -> colors.primary
                        active -> colors.primaryContainer
                        else -> colors.surfaceVariant
                    },
                    CircleShape,
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (done) {
                    Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(20.dp))
                } else {
                    Text(
                        number.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (done || active) colors.onSurface else colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (active && action != null) {
                    Spacer(Modifier.height(12.dp))
                    action()
                }
            }
        }
    }
}
