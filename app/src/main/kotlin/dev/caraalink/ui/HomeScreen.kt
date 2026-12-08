package dev.caraalink.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.displayCutoutPadding
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.caraalink.R
import dev.caraalink.aa.AndroidAutoServer
import dev.caraalink.connection.CarLink
import dev.caraalink.connection.ConnectionSnapshot
import dev.caraalink.connection.ConnectionStateHolder
import dev.caraalink.connection.WirelessPhase
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.service.UsbLinkForegroundService
import dev.caraalink.settings.AppSettings
import dev.caraalink.ui.theme.Dash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SERVER_POLL_MS = 2_000L

private var lastServerRunning = false

/** True while the screen is resumed: polls the head unit server every 2 s. */
@Composable
fun rememberServerRunning(): Boolean {
    val context = LocalContext.current
    // Start from the last answer, not "off": coming back from Settings must not flash the alert colour.
    var running by remember { mutableStateOf(lastServerRunning) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                // Car apps mode is our own car screen: what it needs running is our helper, not Android Auto.
                running = withContext(Dispatchers.IO) {
                    if (AppSettings.carApps(context)) dev.caraalink.shell.CarShell.isRunning(context) else AndroidAutoServer.isRunning()
                }
                lastServerRunning = running
                delay(SERVER_POLL_MS)
            }
        }
    }
    return running
}

@Composable
private fun rememberConnection(): ConnectionSnapshot {
    var snapshot by remember { mutableStateOf(ConnectionStateHolder.snapshot) }
    DisposableEffect(Unit) {
        val main = Handler(Looper.getMainLooper())
        val listener: (ConnectionSnapshot) -> Unit = { s -> main.post { snapshot = s } }
        ConnectionStateHolder.addListener(listener)
        onDispose { ConnectionStateHolder.removeListener(listener) }
    }
    return snapshot
}

/** The wordmark on screens without the settings gear. */
@Composable
fun BrandBar(modifier: Modifier = Modifier) {
    Wordmark(modifier.padding(horizontal = 20.dp, vertical = 16.dp))
}

/** Starts the wireless search: the remembered car, or [address] when the driver picked one. */
fun startWireless(context: Context, address: String? = null, name: String? = null) {
    val intent = Intent(context, UsbLinkForegroundService::class.java).setAction(UsbLinkForegroundService.ACTION_START_WIRELESS)
    if (address != null) intent.putExtra(UsbLinkForegroundService.EXTRA_CAR_ADDRESS, address).putExtra(UsbLinkForegroundService.EXTRA_CAR_NAME, name)
    context.startForegroundService(intent)
}

private fun retryWireless(context: Context, connection: ConnectionSnapshot) {
    val car = carToRetry(connection, AppSettings.wirelessCar(context))
    startWireless(context, car?.address, car?.name)
}

private fun stopLink(context: Context) {
    context.startService(Intent(context, UsbLinkForegroundService::class.java).setAction(UsbLinkForegroundService.ACTION_STOP))
}

@Composable
fun HomeScreen(onOpenSettings: () -> Unit, onOpenNearby: () -> Unit, showSupportBanner: Boolean, onOpenSupport: () -> Unit, onOpenHelp: () -> Unit = {}, onOpenGarage: (GarageSection) -> Unit = {}, onOpenCars: () -> Unit = {}, menuOpen: Boolean = false, onMenuShown: () -> Unit = {}) {
    val context = LocalContext.current
    val serverRunning = rememberServerRunning()
    val connection = rememberConnection()
    val carConnected = connection.phase.isCarConnected()
    val state = homeState(serverRunning, carConnected, connection.wireless)
    val carApps = AppSettings.carApps(context)
    val searchName = carToRetry(connection, AppSettings.wirelessCar(context))?.name
    val carName = connection.carName ?: searchName ?: stringResource(R.string.state_connected)
    val alert = state == HomeState.NEEDS_TAP || state == HomeState.NOT_FOUND || state == HomeState.WIFI_OFF
    val starting by dev.caraalink.shell.HelperStarter.starting.collectAsState()
    LaunchedEffect(serverRunning) { if (serverRunning) helperError = null }
    // Car apps stop with every phone restart: opening the app starts them once by itself.
    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) { dev.caraalink.shell.HelperStarter.startOnOpen(context) } ?: return@LaunchedEffect
        helperError = if (result.isSuccess) null else dev.caraalink.shell.HelperStarter.friendly(context, result.exceptionOrNull())
    }

    val drawer = androidx.compose.material3.rememberDrawerState(
        if (menuOpen) androidx.compose.material3.DrawerValue.Open else androidx.compose.material3.DrawerValue.Closed,
    )
    LaunchedEffect(Unit) { if (menuOpen) onMenuShown() }
    val menuScope = rememberCoroutineScope()
    // Read again whenever the menu closes or the screen comes back: the dot follows what the driver did.
    val menuAlert = remember(drawer.currentValue, connection.phase) { menuNeedsAttention(context) }
    androidx.activity.compose.BackHandler(enabled = drawer.isOpen) { menuScope.launch { drawer.close() } }
    androidx.compose.material3.ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = { CarMenu(onPick = { section -> menuScope.launch { drawer.close() }; onOpenGarage(section) }, onCars = { menuScope.launch { drawer.close() }; onOpenCars() }) },
    ) {
    Column(
        Modifier
            .fillMaxSize()
            .dashGlow(
                when {
                    alert && !(state == HomeState.NEEDS_TAP && carApps) -> Dash.GlowAmber
                    state == HomeState.READY -> Dash.GlowIdle
                    else -> Dash.GlowBlue
                },
            )
            .systemBarsPadding()
            .displayCutoutPadding(),
    ) {
        DashTopBar(onOpenSettings, onOpenMenu = { menuScope.launch { drawer.open() } }, menuAlert = menuAlert)
        if (showSupportBanner) SupportBanner(onOpenSupport, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        BatteryBanner(Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        // Centred in the space between the top bar and the footer: no empty gap at the bottom on tall phones,
        // and it still scrolls when it does not fit.
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val minHeight = maxHeight
        // Phone sideways (or a folding phone open): the car on the left, the rest on the right, nothing pushed off.
        val wide = maxWidth > maxHeight && maxWidth >= 560.dp
        val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
        val pictureWidth = if (wide) minOf(maxWidth / 2 - 24.dp, maxHeight * 2f) else screenWidth
        val hero: @Composable () -> Unit = {
                val car = painterResource(R.drawable.ic_car)
                val warning = rememberVectorPainter(Icons.Rounded.Warning)
                // The driver's own car, when they told us which: shown while all is calm (ready or connected).
                val myCar = remember { dev.caraalink.settings.CarProfile.get(context) }
                val appsOff = state == HomeState.NEEDS_TAP && carApps
                val calm = state == HomeState.READY || state == HomeState.CONNECTED || appsOff
                if (myCar != null && calm) {
                    val status = when {
                        appsOff -> R.string.ring_apps_off
                        state == HomeState.READY -> R.string.ring_ready
                        else -> R.string.ring_connected
                    }
                    MyCarHero(myCar, stringResource(status), pictureWidth, if (appsOff) Dash.Amber else if (state == HomeState.CONNECTED) Dash.Blue else Dash.Muted)
                } else when (state) {
                    HomeState.READY -> StatusRing(RingMode.IDLE, car, stringResource(R.string.ring_ready))
                    HomeState.SEARCHING -> StatusRing(RingMode.SPIN, car, stringResource(R.string.ring_searching))
                    HomeState.CONNECTING -> StatusRing(RingMode.SPIN, car, stringResource(R.string.ring_connecting))
                    HomeState.CONNECTED -> StatusRing(RingMode.FULL, car, stringResource(R.string.ring_connected))
                    // Car apps off is a normal step, not an error: the calm car ring, no yellow hand.
                    HomeState.NEEDS_TAP -> if (carApps) {
                        StatusRing(RingMode.IDLE, car, stringResource(R.string.ring_apps_off))
                    } else {
                        StatusRing(RingMode.ALERT, painterResource(R.drawable.ic_touch_app), stringResource(R.string.ring_needs_tap))
                    }
                    HomeState.NOT_FOUND -> StatusRing(RingMode.ALERT, warning, stringResource(R.string.ring_not_found))
                    HomeState.WIFI_OFF -> StatusRing(RingMode.ALERT, warning, stringResource(R.string.ring_wifi_off))
                }
        }
        val details: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
                Spacer(Modifier.height(22.dp))
                val title = when (state) {
                    HomeState.READY -> stringResource(R.string.home_ready_title)
                    HomeState.NEEDS_TAP -> stringResource(if (carApps) R.string.home_helper_off_title else R.string.home_needs_tap_title)
                    HomeState.CONNECTED -> carName
                    HomeState.SEARCHING, HomeState.CONNECTING -> searchName ?: stringResource(R.string.nearby_your_car)
                    HomeState.NOT_FOUND -> if (connection.wireless == WirelessPhase.FAILED) {
                        stringResource(R.string.home_failed_title, searchName ?: "")
                    } else {
                        stringResource(R.string.home_not_found_title)
                    }
                    HomeState.WIFI_OFF -> stringResource(R.string.home_wifi_off_title)
                }
                val body = when (state) {
                    HomeState.READY -> R.string.home_ready_body
                    HomeState.NEEDS_TAP -> if (carApps) R.string.home_helper_off_body else R.string.home_needs_tap_body
                    HomeState.CONNECTED -> if (carApps) R.string.dd_home_connected_body else R.string.home_connected_body
                    HomeState.SEARCHING -> R.string.home_searching_body
                    HomeState.CONNECTING -> if (carApps) R.string.dd_home_connecting_body else R.string.home_connecting_body
                    HomeState.NOT_FOUND -> R.string.home_not_found_body
                    HomeState.WIFI_OFF -> R.string.home_wifi_off_body
                }
                Text(title, style = MaterialTheme.typography.headlineMedium, color = Dash.Text, textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                val bodyText = when {
                    state != HomeState.NEEDS_TAP || !carApps -> stringResource(body)
                    starting -> stringResource(R.string.helper_auto_starting)
                    else -> helperError ?: stringResource(body)
                }
                Text(bodyText, style = MaterialTheme.typography.bodyLarge, color = Dash.Muted, textAlign = TextAlign.Center)
                if (state == HomeState.NEEDS_TAP && !carApps) {
                    Spacer(Modifier.height(20.dp))
                    MenuHint(stringResource(R.string.menu_start_server))
                }
                if (state == HomeState.NOT_FOUND) {
                    connection.suggestion?.let { found -> Spacer(Modifier.height(18.dp)); SuggestionTile(found.name) { startWireless(context, found.address, found.name) } }
                }
                // The next step and the lights sit right under the text, like the chosen design: no empty gap in the middle.
                Spacer(Modifier.height(22.dp))
                HomeActions(state, connection, onOpenNearby)
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(36.dp, Alignment.CenterHorizontally)) {
                    Telltale(painterResource(R.drawable.ic_server), stringResource(if (carApps) R.string.tile_helper else R.string.tile_server), if (serverRunning) Lamp.ON else Lamp.ALERT)
                    val cable = carConnected && connection.link == CarLink.CABLE
                    Telltale(
                        painterResource(if (cable) R.drawable.ic_usb else R.drawable.ic_wifi),
                        stringResource(
                            when {
                                !carConnected -> R.string.tile_link
                                cable -> R.string.link_cable_short
                                else -> R.string.link_wireless_short
                            },
                        ),
                        when {
                            carConnected -> Lamp.ON
                            state == HomeState.WIFI_OFF -> Lamp.ALERT
                            else -> Lamp.OFF
                        },
                    )
                    Telltale(painterResource(R.drawable.ic_car), stringResource(R.string.tile_car), if (carConnected) Lamp.ON else Lamp.OFF)
                }
                if (!carConnected) ParkedTile(connection)
        }
        if (wide) {
            Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { hero() }
                Spacer(Modifier.width(24.dp))
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Spacer(Modifier.height(8.dp))
                    details()
                    Spacer(Modifier.height(8.dp))
                }
            }
        } else {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = minHeight).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.height(12.dp))
            hero()
            details()
            Spacer(Modifier.height(16.dp))
        }
        }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val config = androidx.compose.ui.platform.LocalConfiguration.current
            if (config.screenWidthDp > config.screenHeightDp && config.screenWidthDp >= 560) {
                // Sideways: each link centred under its half (help under the car, logs under the status).
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { DashLink(stringResource(R.string.dd_home_help), onOpenHelp) }
                    Spacer(Modifier.width(24.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { SendLogsLink() }
                }
            } else {
                Row(Modifier.widthIn(max = PAGE_MAX_WIDTH).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    DashLink(stringResource(R.string.dd_home_help), onOpenHelp)
                    SendLogsLink()
                }
            }
        }
    }
    }
}

/** The main and secondary actions; each state offers its own next step. */
@Composable
private fun HomeActions(state: HomeState, connection: ConnectionSnapshot, onOpenNearby: () -> Unit) {
    val context = LocalContext.current
    when (state) {
        HomeState.READY -> GlowButton(stringResource(R.string.home_connect_wireless), onOpenNearby)
        HomeState.SEARCHING, HomeState.CONNECTING -> DashLink(stringResource(R.string.home_use_another_car), onOpenNearby)
        HomeState.CONNECTED -> if (connection.link == CarLink.WIRELESS) DashLink(stringResource(R.string.home_disconnect)) { stopLink(context) }
        HomeState.NEEDS_TAP -> if (AppSettings.carApps(context)) StartHelperButton() else AmberButton(stringResource(R.string.open_aa), { AndroidAutoServer.openSettings(context) })
        HomeState.NOT_FOUND -> {
            GlowButton(stringResource(R.string.home_try_again), { retryWireless(context, connection) })
            Spacer(Modifier.height(4.dp))
            DashLink(stringResource(R.string.home_choose_car), onOpenNearby)
        }
        HomeState.WIFI_OFF -> {
            AmberButton(stringResource(R.string.home_wifi_settings), { context.startActivity(Intent(Settings.Panel.ACTION_WIFI)) })
            Spacer(Modifier.height(4.dp))
            DashLink(stringResource(R.string.home_try_again)) { retryWireless(context, connection) }
        }
    }
}

/** Car apps mode: starts our helper through Wireless debugging (needed again after every phone restart). */
@Composable
private fun StartHelperButton() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val starting by dev.caraalink.shell.HelperStarter.starting.collectAsState()
    AmberButton(stringResource(if (starting) R.string.settings_car_apps_starting else R.string.settings_car_apps_start), {
        if (!starting) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { dev.caraalink.shell.HelperStarter.start(context) } ?: return@launch
                helperError = if (result.isSuccess) null else dev.caraalink.shell.HelperStarter.friendly(context, result.exceptionOrNull())
                if (result.isSuccess) Toast.makeText(context, context.getString(R.string.car_apps_started), Toast.LENGTH_LONG).show()
            }
        }
    })
}

/** Why the last start failed, in plain words; shown on the home screen until a start works. */
private var helperError by mutableStateOf<String?>(null)

private enum class LogsStep { ASK, SENDING, SENT, FAILED }

/**
 * Asks first (what gets sent), uploads the redacted logs, and shows the code to quote on Facebook.
 * Without internet the zip can still go out through the share sheet.
 */
@Composable
fun SendLogsLink() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<LogsStep?>(null) }
    var code by remember { mutableStateOf("") }
    fun send() {
        step = LogsStep.SENDING
        scope.launch {
            val result = withContext(Dispatchers.IO) { dev.caraalink.diagnostics.LogUploader.upload(context) }
            result.onSuccess { code = it; step = LogsStep.SENT }
                .onFailure { DiagnosticLogger(context, "app").log("logs upload failed: ${it.message}"); step = LogsStep.FAILED }
        }
    }
    fun shareFile() {
        step = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { DiagnosticLogger(context, "app").shareAllLogsIntent() } }
                .onSuccess { context.startActivity(Intent.createChooser(it, null)) }
                .onFailure { Toast.makeText(context, it.toString(), Toast.LENGTH_LONG).show() }
        }
    }
    Spacer(Modifier.height(4.dp))
    DashLink(stringResource(R.string.home_send_logs)) { step = LogsStep.ASK }
    when (step) {
        LogsStep.ASK -> androidx.compose.material3.AlertDialog(
            onDismissRequest = { step = null },
            title = { Text(stringResource(R.string.logs_send_title)) },
            text = { Text(stringResource(R.string.logs_send_body) + "\n\n" + stringResource(R.string.logs_privacy_more)) },
            confirmButton = { androidx.compose.material3.TextButton({ send() }) { Text(stringResource(R.string.logs_send_ok)) } },
            dismissButton = { androidx.compose.material3.TextButton({ step = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
        LogsStep.SENDING -> androidx.compose.material3.AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.logs_sending)) },
            text = { androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
        LogsStep.SENT -> androidx.compose.material3.AlertDialog(
            onDismissRequest = { step = null },
            title = { Text(stringResource(R.string.logs_sent_title)) },
            text = { Text(stringResource(R.string.logs_sent_body, code)) },
            confirmButton = { androidx.compose.material3.TextButton({ step = null }) { Text(stringResource(R.string.logs_done)) } },
            dismissButton = {
                androidx.compose.material3.TextButton({
                    val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                    clip.setPrimaryClip(android.content.ClipData.newPlainText("DriveDeck", code))
                    Toast.makeText(context, context.getString(R.string.logs_copied), Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.logs_copy)) }
            },
        )
        LogsStep.FAILED -> androidx.compose.material3.AlertDialog(
            onDismissRequest = { step = null },
            title = { Text(stringResource(R.string.logs_failed_title)) },
            text = { Text(stringResource(R.string.logs_failed_body)) },
            confirmButton = { androidx.compose.material3.TextButton({ send() }) { Text(stringResource(R.string.logs_retry)) } },
            dismissButton = { androidx.compose.material3.TextButton({ shareFile() }) { Text(stringResource(R.string.logs_share_file)) } },
        )
        null -> {}
    }
}

/** The home screen's picture of the driver's car, its name, and the status word under it. */
@Composable
private fun MyCarHero(car: dev.caraalink.settings.CarProfile, status: String, pictureWidth: androidx.compose.ui.unit.Dp, statusColor: androidx.compose.ui.graphics.Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // Edge to edge, no card: the car is the star of the screen.
        CarPicture(car.paint, Modifier.requiredWidth(pictureWidth), framed = false)
        Spacer(Modifier.height(10.dp))
        Text(
            listOfNotNull(car.title, status.uppercase()).joinToString("  ·  "),
            color = statusColor,
            fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp, textAlign = TextAlign.Center,
        )
    }
}

/** A device with the remembered car's name, one tap away. */
/** "¿Dónde me estacioné?": where the car was left, with walking directions; read again whenever the link changes. */
@Composable
private fun ParkedTile(connection: ConnectionSnapshot) {
    val context = LocalContext.current
    var spot by remember(connection.phase) { mutableStateOf(dev.caraalink.service.ParkedCar.get(context)) }
    val s = spot ?: return
    val ago = android.text.format.DateUtils.getRelativeTimeSpanString(
        s.at, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
    ).toString()
    Spacer(Modifier.height(18.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Dash.Tile)
            .border(1.dp, Dash.Blue.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_car), contentDescription = null, tint = Dash.Blue)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.parked_title), color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.parked_when, ago), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { dev.caraalink.service.ParkedCar.clear(context); spot = null }) {
                Text(stringResource(R.string.parked_hide), color = Dash.Muted)
            }
            Spacer(Modifier.width(6.dp))
            TextButton(onClick = {
                runCatching { context.startActivity(dev.caraalink.service.ParkedCar.directions(context, s).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) {
                Text(stringResource(R.string.parked_go), color = Dash.Blue, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SuggestionTile(name: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Dash.Tile)
            .border(1.dp, Dash.Blue.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_car), contentDescription = null, tint = Dash.Blue)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.home_found_nearby, name), color = Dash.Text, style = MaterialTheme.typography.bodyLarge)
    }
}
