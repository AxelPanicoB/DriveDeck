package dev.caraalink.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.caraalink.settings.AppSettings
import dev.caraalink.ui.theme.Dash
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import dev.caraalink.R
import dev.caraalink.settings.SettingsActivity
import dev.caraalink.update.UpdateChecker

/** Widest a page's content gets, with the phone turned sideways. */
internal val PAGE_MAX_WIDTH = 640.dp

/** Page with a back arrow and a title; Settings, Help and About share it. */
@Composable
fun SubScreen(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxSize().dashGlow(Dash.GlowIdle), color = Color.Transparent, contentColor = Dash.Text) {
        Column(Modifier.fillMaxSize().systemBarsPadding().displayCutoutPadding()) {
            // Same look as the home bar: a round button and the title in plain words.
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp).clip(CircleShape).background(Dash.Tile)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.car_pick_back), tint = Color(0xFFC9CDD3))
                }
                Spacer(Modifier.width(14.dp))
                Text(title, color = Dash.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            // Turned sideways: a readable column in the middle, not lines across the whole phone.
            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = PAGE_MAX_WIDTH).fillMaxWidth(), content = content)
            }
        }
    }
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onHelp: () -> Unit, onAbout: () -> Unit, onSupport: () -> Unit, onMyCar: () -> Unit = {}, onPrivacy: () -> Unit = {}) {
    val context = LocalContext.current
    SubScreen(stringResource(R.string.settings), onBack) {
        MyCarRow(onMyCar)
        WirelessCarRow()
        VideoGroup()
        CarHomeGroup()
        CarAppsGroup()
        DashGroup {
            SettingsRow(rememberVectorPainter(Icons.Rounded.Refresh), stringResource(R.string.settings_updates)) {
                UpdateChecker.checkNow(context, manual = true)
            }
            SettingsRow(painterResource(R.drawable.ic_help), stringResource(R.string.help), onClick = onHelp)
            SettingsRow(rememberVectorPainter(Icons.Rounded.Info), stringResource(R.string.settings_about), onClick = onAbout)
            SettingsRow(rememberVectorPainter(Icons.Rounded.Lock), stringResource(R.string.settings_privacy), onClick = onPrivacy)
            SettingsRow(painterResource(R.drawable.ic_tune), stringResource(R.string.settings_advanced)) {
                context.startActivity(Intent(context, SettingsActivity::class.java))
            }
        }
        // Only the build (it shows in screenshots users send); "Basado en AA Bridge" lives in About.
        Text(
            "DriveDeck v${dev.caraalink.BuildConfig.VERSION_NAME} (${dev.caraalink.BuildConfig.GIT_SHA})",
            color = Dash.Muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
        )
    }
}

/** "Tu carro": the brand, model and paint shown on the home screen. */
@Composable
private fun MyCarRow(onClick: () -> Unit) {
    val context = LocalContext.current
    val car = dev.caraalink.settings.CarProfile.get(context)
    val paint = car?.paint?.let { stringResource(it.name) }
    val summary = listOfNotNull(car?.title, paint).joinToString(" · ").ifEmpty { stringResource(R.string.settings_my_car_none) }
    DashGroup {
        SettingsRow(painterResource(R.drawable.ic_car), stringResource(R.string.settings_my_car), summary, onClick)
    }
}

/** The remembered car, with Forget; hidden when there is none. */
@Composable
private fun WirelessCarRow() {
    val context = LocalContext.current
    var car by remember { mutableStateOf(AppSettings.wirelessCar(context)) }
    val name = car?.name ?: return
    DashGroup {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_wireless_car), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(name) },
            leadingContent = { Icon(painterResource(R.drawable.ic_car), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                TextButton(onClick = {
                    AppSettings.setWirelessCar(context, null)
                    car = null
                }) { Text(stringResource(R.string.settings_forget), fontWeight = FontWeight.Bold) }
            },
        )
    }
}

/** Performance mode and Android Auto size: the two video settings worth having outside Advanced. */
@Composable
private fun VideoGroup() {
    val context = LocalContext.current
    var perf by remember { mutableStateOf(AppSettings.performanceMode(context)) }
    var size by remember { mutableStateOf(AppSettings.aaSize(context)) }
    var picking by remember { mutableStateOf(false) }
    // AA can't change these mid-session: reconnect it if it's running, like Advanced does.
    fun applied() {
        val reconnect = dev.caraalink.aa.AaReconnectBus.onVideoSettingsChanged
        if (reconnect != null) {
            android.widget.Toast.makeText(context, R.string.settings_reconnecting, android.widget.Toast.LENGTH_SHORT).show()
            reconnect()
        }
    }
    val sizeLabels = mapOf(
        AppSettings.AaSize.SMALL to stringResource(R.string.aa_size_small),
        AppSettings.AaSize.NORMAL to stringResource(R.string.aa_size_normal),
        AppSettings.AaSize.LARGE to stringResource(R.string.aa_size_large),
        AppSettings.AaSize.XLARGE to stringResource(R.string.aa_size_xlarge),
    )
    DashGroup {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_performance), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(stringResource(R.string.settings_performance_body), color = Dash.Muted) },
            leadingContent = { Icon(painterResource(R.drawable.ic_tune), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = perf, onCheckedChange = {
                    perf = it
                    AppSettings.setPerformanceMode(context, it)
                    applied()
                })
            },
        )
        SettingsRow(
            painterResource(R.drawable.ic_car), stringResource(R.string.settings_aa_size),
            supporting = sizeLabels[size],
        ) { picking = true }
        // Notification access, only to show the song title on the car dashboard.
        var songAccess by remember { mutableStateOf(dev.caraalink.service.NowPlaying.hasAccess(context)) }
        val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
        androidx.compose.runtime.LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                songAccess = dev.caraalink.service.NowPlaying.hasAccess(context)
            }
        }
        SettingsRow(
            rememberVectorPainter(Icons.Rounded.Info), stringResource(R.string.settings_song),
            supporting = stringResource(if (songAccess) R.string.settings_song_on else R.string.settings_song_off),
        ) {
            if (!songAccess) android.widget.Toast.makeText(context, R.string.settings_song_hint, android.widget.Toast.LENGTH_LONG).show()
            context.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }
    if (picking) {
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(stringResource(R.string.settings_aa_size)) },
            text = {
                Column {
                    Text(stringResource(R.string.settings_aa_size_body), color = Dash.Muted, modifier = Modifier.padding(bottom = 8.dp))
                    AppSettings.AaSize.values().forEach { option ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                picking = false
                                if (option != size) {
                                    size = option
                                    AppSettings.setAaSize(context, option)
                                    applied()
                                }
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == size, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(sizeLabels.getValue(option))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

/** The car's home screen: colour theme, the driver's car photo, weather on/off. */
@Composable
private fun CarHomeGroup() {
    val context = LocalContext.current
    var theme by remember { mutableStateOf(AppSettings.dashTheme(context)) }
    var hasPhoto by remember { mutableStateOf(AppSettings.carPhoto(context).exists()) }
    var weather by remember { mutableStateOf(AppSettings.dashWeather(context)) }
    var notices by remember { mutableStateOf(AppSettings.carNotices(context) == true) }
    var nightDim by remember { mutableStateOf(AppSettings.nightDim(context)) }
    var saver by remember { mutableStateOf(AppSettings.screenSaver(context)) }
    var saverMin by remember { mutableStateOf(AppSettings.screenSaverMinutes(context)) }
    var debugGuard by remember { mutableStateOf(AppSettings.debugGuard(context)) }
    var touchGuard by remember { mutableStateOf(AppSettings.touchGuard(context)) }
    var usbKick by remember { mutableStateOf(AppSettings.usbKick(context)) }
    var screenAwake by remember { mutableStateOf(AppSettings.screenAwake(context)) }
    val canGuard = remember { dev.caraalink.shell.DebugGuard.canToggle(context) }
    var pickingTheme by remember { mutableStateOf(false) }
    var photoMenu by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) scope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { saveCarPhoto(context, uri) }
            hasPhoto = AppSettings.carPhoto(context).exists()
            if (ok) android.widget.Toast.makeText(context, R.string.settings_car_photo_saved, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    fun choosePhoto() = pickPhoto.launch(
        androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly),
    )
    val themeLabels = mapOf(
        AppSettings.DashTheme.AUTO to stringResource(R.string.theme_auto),
        AppSettings.DashTheme.NIGHT to stringResource(R.string.theme_night),
        AppSettings.DashTheme.SKY to stringResource(R.string.theme_sky),
        AppSettings.DashTheme.MINT to stringResource(R.string.theme_mint),
        AppSettings.DashTheme.GALAXY to stringResource(R.string.theme_galaxy),
    )
    Text(
        stringResource(R.string.settings_dash).uppercase(), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp, modifier = Modifier.padding(start = 28.dp, top = 12.dp, bottom = 2.dp),
    )
    DashGroup {
        SettingsRow(painterResource(R.drawable.ic_tune), stringResource(R.string.settings_dash_theme), supporting = themeLabels[theme]) {
            pickingTheme = true
        }
        SettingsRow(
            painterResource(R.drawable.ic_car), stringResource(R.string.settings_car_photo),
            supporting = stringResource(if (hasPhoto) R.string.settings_car_photo_set else R.string.settings_car_photo_none),
        ) { if (hasPhoto) photoMenu = true else choosePhoto() }
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_weather), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(stringResource(R.string.settings_weather_body), color = Dash.Muted) },
            leadingContent = { Icon(rememberVectorPainter(Icons.Rounded.Info), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = weather, onCheckedChange = {
                    weather = it
                    AppSettings.setDashWeather(context, it)
                })
            },
        )
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_car_notices), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(stringResource(R.string.settings_car_notices_body), color = Dash.Muted) },
            leadingContent = { Icon(rememberVectorPainter(Icons.Rounded.Info), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = notices, onCheckedChange = {
                    notices = it
                    AppSettings.setCarNotices(context, it)
                })
            },
        )
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_night_dim), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(stringResource(R.string.settings_night_dim_body), color = Dash.Muted) },
            leadingContent = { Icon(rememberVectorPainter(Icons.Rounded.Info), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = nightDim, onCheckedChange = {
                    nightDim = it
                    AppSettings.setNightDim(context, it)
                })
            },
        )
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_screensaver), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = {
                Column {
                    Text(stringResource(R.string.settings_screensaver_body, saverMin), color = Dash.Muted)
                    // How long first: some want it soon, others only on a long stop.
                    if (saver) Row(Modifier.padding(top = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                        AppSettings.SCREEN_SAVER_CHOICES.forEach { m ->
                            androidx.compose.material3.FilterChip(
                                selected = m == saverMin,
                                onClick = { saverMin = m; AppSettings.setScreenSaverMinutes(context, m) },
                                label = { Text(stringResource(R.string.settings_screensaver_min, m)) },
                            )
                        }
                    }
                }
            },
            leadingContent = { Icon(rememberVectorPainter(Icons.Rounded.Info), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = saver, onCheckedChange = {
                    saver = it
                    AppSettings.setScreenSaver(context, it)
                })
            },
        )
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_debug_guard), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = {
                Text(stringResource(if (canGuard) R.string.settings_debug_guard_body else R.string.settings_debug_guard_need), color = Dash.Muted)
            },
            leadingContent = { Icon(rememberVectorPainter(Icons.Rounded.Info), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = debugGuard && canGuard, enabled = canGuard, onCheckedChange = {
                    debugGuard = it
                    AppSettings.setDebugGuard(context, it)
                    // Turned off while debugging is off: put it back now, not at the next car.
                    if (!it) dev.caraalink.shell.DebugGuard.restore(context)
                })
            },
        )
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_touch_guard), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = {
                Text(stringResource(if (canGuard) R.string.settings_touch_guard_body else R.string.settings_debug_guard_need), color = Dash.Muted)
            },
            leadingContent = { Icon(rememberVectorPainter(Icons.Rounded.Info), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = touchGuard && canGuard, enabled = canGuard, onCheckedChange = {
                    touchGuard = it
                    AppSettings.setTouchGuard(context, it)
                    // Turned off while the touch service is off: put it back now, not at the next car.
                    if (!it) dev.caraalink.service.TouchGuard.restore(context)
                })
            },
        )
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_usb_kick), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(stringResource(R.string.settings_usb_kick_body), color = Dash.Muted) },
            leadingContent = { Icon(rememberVectorPainter(Icons.Rounded.Info), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = usbKick, onCheckedChange = {
                    usbKick = it
                    AppSettings.setUsbKick(context, it)
                    // Tell the running helper now; a stopped one hears it on the next connection.
                    Thread { dev.caraalink.shell.CarShell.Client.open(context)?.close() }.start()
                })
            },
        )
        if (AppSettings.screenAwakeApplies) ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_screen_awake), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(stringResource(R.string.settings_screen_awake_body), color = Dash.Muted) },
            leadingContent = { Icon(rememberVectorPainter(Icons.Rounded.Info), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = screenAwake, onCheckedChange = {
                    screenAwake = it
                    AppSettings.setScreenAwake(context, it)
                })
            },
        )
    }
    if (pickingTheme) {
        AlertDialog(
            onDismissRequest = { pickingTheme = false },
            title = { Text(stringResource(R.string.settings_dash_theme)) },
            text = {
                Column {
                    AppSettings.DashTheme.values().forEach { option ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                pickingTheme = false
                                theme = option
                                AppSettings.setDashTheme(context, option)
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == theme, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(themeLabels.getValue(option))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickingTheme = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    if (photoMenu) {
        AlertDialog(
            onDismissRequest = { photoMenu = false },
            title = { Text(stringResource(R.string.settings_car_photo)) },
            confirmButton = {
                TextButton(onClick = { photoMenu = false; choosePhoto() }) { Text(stringResource(R.string.settings_car_photo_change)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    photoMenu = false
                    AppSettings.carPhoto(context).delete()
                    hasPhoto = false
                }) { Text(stringResource(R.string.settings_car_photo_remove)) }
            },
        )
    }
}

/** Car apps mode: on/off, one-time pairing, and starting the helper after each phone restart. */
@Composable
private fun CarAppsGroup() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(AppSettings.carApps(context)) }
    var paired by remember { mutableStateOf(dev.caraalink.shell.CarShell.isPaired(context)) }
    var running by remember { mutableStateOf<Boolean?>(null) }
    val starting by dev.caraalink.shell.HelperStarter.starting.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.LaunchedEffect(owner) {
        owner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                paired = dev.caraalink.shell.CarShell.isPaired(context)
                running = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.caraalink.shell.CarShell.isRunning(context) }
                kotlinx.coroutines.delay(3_000)
            }
        }
    }
    Text(
        stringResource(R.string.settings_car_apps).uppercase(), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp, modifier = Modifier.padding(start = 28.dp, top = 12.dp, bottom = 2.dp),
    )
    DashGroup {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.settings_car_apps), style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(stringResource(R.string.settings_car_apps_body), color = Dash.Muted) },
            leadingContent = { Icon(painterResource(R.drawable.ic_car), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = {
                Switch(checked = on, onCheckedChange = {
                    on = it
                    AppSettings.setCarApps(context, it)
                })
            },
        )
        if (on) {
            SettingsRow(
                rememberVectorPainter(Icons.Rounded.Refresh), stringResource(R.string.settings_car_apps_pair),
                supporting = stringResource(R.string.settings_car_apps_pair_body),
            ) { dev.caraalink.shell.CarShellPairing.begin(context) }
            if (paired) {
                SettingsRow(
                    painterResource(R.drawable.ic_tune), stringResource(R.string.settings_car_apps_start),
                    supporting = stringResource(
                        when {
                            starting -> R.string.settings_car_apps_starting
                            running == true -> R.string.settings_car_apps_running
                            else -> R.string.settings_car_apps_stopped
                        },
                    ),
                ) {
                    if (starting) return@SettingsRow
                    scope.launch {
                        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.caraalink.shell.HelperStarter.start(context) }
                            ?: return@launch
                        running = result.isSuccess
                        if (result.isFailure) paired = dev.caraalink.shell.CarShell.isPaired(context)
                        val text = if (result.isSuccess) context.getString(R.string.car_apps_started)
                        else dev.caraalink.shell.HelperStarter.friendly(context, result.exceptionOrNull())
                        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
}

/** Copies the picked photo in, upright and no wider than the car screen needs. */
private fun saveCarPhoto(context: android.content.Context, uri: android.net.Uri): Boolean = runCatching {
    val resolver = context.contentResolver
    val rotation = resolver.openInputStream(uri)?.use {
        when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } ?: 0f
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1400) sample *= 2
    val raw = resolver.openInputStream(uri)?.use {
        android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return@runCatching false
    val upright = if (rotation == 0f) raw else android.graphics.Bitmap.createBitmap(
        raw, 0, 0, raw.width, raw.height, android.graphics.Matrix().apply { postRotate(rotation) }, true,
    )
    AppSettings.carPhoto(context).outputStream().use { upright.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
    true
}.getOrDefault(false)

/** A dashboard tile holding a few rows. */
@Composable
private fun DashGroup(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(shape).background(Dash.Tile).border(1.dp, Dash.TileBorder, shape),
        content = content,
    )
}

@Composable
private fun SettingsRow(icon: Painter, label: String, supporting: String? = null, onClick: () -> Unit) {
    // Each label reads in its own script's direction (the support row is Arabic on every phone) but stays on the list's side.
    val side = if (LocalLayoutDirection.current == LayoutDirection.Ltr) TextAlign.Left else TextAlign.Right
    val own = TextStyle(textDirection = TextDirection.Content, textAlign = side)
    ListItem(
        headlineContent = { Text(label, style = MaterialTheme.typography.bodyLarge.merge(own)) },
        supportingContent = supporting?.let { { Text(it, color = Dash.Muted, style = LocalTextStyle.current.merge(own)) } },
        leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}
