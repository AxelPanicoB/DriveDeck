package dev.caraalink.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.caraalink.R
import dev.caraalink.service.CarReminders
import dev.caraalink.settings.CarProfile
import dev.caraalink.settings.Backup
import dev.caraalink.settings.Cars
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.caraalink.ui.theme.Dash

/**
 * "Mis carros": which car the app is about, and the others with their own records. Picking one switches the
 * home screen, the menu and the reminders' pages to it; [onEdit] opens "Tu carro" for the selected one.
 */
@Composable
fun CarsScreen(onBack: () -> Unit, onEdit: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val ids = remember(version) { Cars.ids(context) }
    val current = remember(version) { Cars.current(context) }
    var removing by remember { mutableStateOf<String?>(null) }
    SubScreen(stringResource(R.string.cars_title), onBack) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            ids.forEach { id ->
                val selected = id == current
                val paint = remember(version, id) { Cars.with(id) { CarProfile.get(context)?.paint } }
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(16.dp))
                        .clickable { Cars.select(context, id); version++ },
                    colors = CardDefaults.cardColors(containerColor = Dash.Tile),
                    border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) Dash.Blue else Dash.TileBorder),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painterResource(R.drawable.ic_car), contentDescription = null,
                            tint = paint?.let { Color(it.argb) } ?: Dash.Muted, modifier = Modifier.size(36.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(remember(version, id) { Cars.name(context, id) }, color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                            Text(
                                stringResource(if (selected) R.string.cars_selected else R.string.cars_tap_to_pick),
                                color = if (selected) Dash.Blue else Dash.Muted, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (selected) DashLink(stringResource(R.string.cars_edit), onEdit)
                        else if (ids.size > 1) Text("✕", color = Dash.Muted, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { removing = id }.padding(8.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            GlowButton(stringResource(R.string.cars_add), {
                Cars.add(context)
                version++
                onEdit()
            })
            Text(
                stringResource(R.string.cars_note), color = Dash.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            )
            BackupCard { version++ }
            Spacer(Modifier.height(24.dp))
        }
    }
    removing?.let { id ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.cars_remove_title, Cars.name(context, id))) },
            text = { Text(stringResource(R.string.cars_remove_body)) },
            confirmButton = {
                TextButton({
                    Cars.remove(context, id); removing = null; version++
                    CarReminders.check(context)
                }) { Text(stringResource(R.string.garage_remove)) }
            },
            dismissButton = { TextButton({ removing = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

/**
 * Everything of "Mi carro" in one file the driver keeps (Drive, a computer...), and back. We never see it: Android's
 * own file picker decides where it goes.
 */
@Composable
private fun BackupCard(onRestored: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<android.net.Uri?>(null) }
    fun toast(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)!!.use { Backup.write(context, it) } }
            }
            busy = false
            toast(context.getString(if (ok.isSuccess) R.string.backup_saved else R.string.backup_save_failed))
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoring = uri }
    Card(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Dash.Tile),
        border = BorderStroke(1.dp, Dash.TileBorder),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.backup_title), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.backup_body), color = Dash.Text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            GlowButton(stringResource(if (busy) R.string.backup_working else R.string.backup_save), {
                if (!busy) save.launch(Backup.fileName())
            }, Modifier.alpha(if (busy) 0.4f else 1f))
            Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                DashLink(stringResource(R.string.backup_restore)) { if (!busy) open.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed")) }
            }
            Text(stringResource(R.string.backup_private), color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        }
    }
    restoring?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text(stringResource(R.string.backup_restore_title)) },
            text = { Text(stringResource(R.string.backup_restore_body)) },
            confirmButton = {
                TextButton({
                    restoring = null
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { context.contentResolver.openInputStream(uri)!!.use { Backup.read(context, it).getOrThrow() } }
                        }
                        busy = false
                        result.onSuccess {
                            toast(context.resources.getQuantityString(R.plurals.backup_restored, it, it))
                            CarReminders.check(context)
                            onRestored()
                        }.onFailure { toast(context.getString(R.string.backup_restore_failed)) }
                    }
                }) { Text(stringResource(R.string.backup_restore_go)) }
            },
            dismissButton = { TextButton({ restoring = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
