package dev.caraalink.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.caraalink.R
import dev.caraalink.ui.theme.Dash
import kotlinx.coroutines.delay

/** Android Auto's package: its head unit server dies with its process. */
private const val AA_PACKAGE = "com.google.android.projection.gearhead"

private fun Context.unrestricted(pkg: String): Boolean =
    getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(pkg) != false

/**
 * Battery savers (HyperOS/MIUI above all) kill background apps, and with them
 * Android Auto's head unit server and our car service. While either app is
 * still battery-restricted, this banner offers the fix: the system's own
 * "allow" dialog for us, then Android Auto's app info page (Battery → No
 * restrictions), which no app can change for another.
 */
@Composable
fun BatteryBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var ours by remember { mutableStateOf(true) }
    var aa by remember { mutableStateOf(true) }
    val prefs = remember { context.getSharedPreferences("battery_banner", Context.MODE_PRIVATE) }
    var hidden by remember { mutableStateOf(prefs.getBoolean("hidden", false)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                ours = context.unrestricted(context.packageName)
                aa = context.unrestricted(AA_PACKAGE)
                delay(3_000)
            }
        }
    }
    if (hidden || (ours && aa)) return

    val ink = Dash.Text
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Dash.Tile)
            .border(1.dp, Dash.Amber.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
            .clickable { fixBattery(context, ours) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Warning, contentDescription = null, tint = Dash.Amber, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.battery_title), color = ink, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(if (ours) R.string.battery_body_aa else R.string.battery_body_ours),
                color = Dash.Muted, fontSize = 13.sp,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            Icons.Rounded.Close, contentDescription = stringResource(R.string.battery_hide), tint = ink,
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(18.dp))
                .clickable { prefs.edit().putBoolean("hidden", true).apply(); hidden = true }
                .padding(6.dp),
        )
    }
}

@SuppressLint("BatteryLife")
private fun fixBattery(context: Context, oursDone: Boolean) {
    if (!oursDone) {
        val asked = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
            )
        }
        if (asked.isSuccess) return
    }
    val pkg = if (oursDone) AA_PACKAGE else context.packageName
    Toast.makeText(context, R.string.battery_hint, Toast.LENGTH_LONG).show()
    runCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
    }
}
