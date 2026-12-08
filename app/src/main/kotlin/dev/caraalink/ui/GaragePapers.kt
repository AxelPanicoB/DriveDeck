package dev.caraalink.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.caraalink.R
import dev.caraalink.settings.CarRules
import dev.caraalink.settings.Garage
import dev.caraalink.settings.Holo
import dev.caraalink.settings.MxState
import dev.caraalink.settings.Plate
import dev.caraalink.settings.feeName
import dev.caraalink.ui.theme.Dash
import java.util.Calendar
import java.util.Locale

private const val DAY = 24 * 60 * 60 * 1000L

private fun longDate(t: Long): String =
    DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEE d MMMM"), t).toString()

private fun shortDate(t: Long): String =
    DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "d MMM yyyy"), t).toString()

@Composable
private fun PaperCard(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Dash.Tile),
        border = BorderStroke(1.dp, Dash.TileBorder),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

/** "Hoy sí circulas" / "Hoy no circulas", and the next day the car rests. */
fun hncToday(context: Context, plate: Plate, now: Long = System.currentTimeMillis()): Pair<Boolean, String> {
    val today = Calendar.getInstance().apply { timeInMillis = now }
    val rests = CarRules.rests(plate, today) != null
    if (!plate.state.hnc) return false to context.getString(R.string.hnc_none, plate.state.label)
    if (plate.holo == Holo.H00 || plate.holo == Holo.H0) return false to context.getString(R.string.hnc_exempt, plate.holo.label)
    if (rests) return true to context.getString(R.string.hnc_today_no)
    val next = (1..35).map { Calendar.getInstance().apply { timeInMillis = now + it * DAY } }.firstOrNull { CarRules.rests(plate, it) != null }
    return false to if (next != null) context.getString(R.string.hnc_today_yes, longDate(next.timeInMillis)) else context.getString(R.string.hnc_today_yes_plain)
}

@Composable
fun HncCard(plate: Plate?, onSavePlate: (Plate?) -> Unit) {
    val context = LocalContext.current
    if (plate != null) PaperCard(stringResource(R.string.hnc_title)) {
        val (rests, text) = hncToday(context, plate)
        Text(text, color = if (rests) Dash.Amber else Dash.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            if (plate.state.hnc) stringResource(R.string.hnc_rules, plate.digit, plate.holo.label) + if (plate.state == MxState.MEX) "\n" + stringResource(R.string.hnc_edomex) else ""
            else stringResource(R.string.hnc_none_body),
            color = Dash.Muted, style = MaterialTheme.typography.bodySmall,
        )
    }
    // The plate form is always on the page: filled in when known, so changing it is just picking again.
    PaperCard(stringResource(R.string.plate_title)) {
        if (plate == null) {
            Text(stringResource(R.string.hnc_empty), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
        }
        PlateForm(plate, onSavePlate)
    }
}

/** Seguro: when the policy has to be renewed (reminded 15 days before), and the policy itself on the phone. */
@Composable
fun InsuranceCard(version: Int, onChanged: () -> Unit) {
    var picking by remember { mutableStateOf<String?>(null) }
    OnPhoneNotice()
    PaperCard(stringResource(R.string.insurance_renew_title)) {
        DateRow(Garage.INSURANCE, stringResource(R.string.insurance_renew_name), version, System.currentTimeMillis()) { picking = it }
        Text(stringResource(R.string.insurance_renew_note), color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
    }
    PolicyCard(version, onChanged)
    PaperDateDialog(picking, { picking = null }, onChanged)
}

/** The yearly payment, under the name it has in the driver's state (tenencia, refrendo, revista...). */
@Composable
fun FeeCard(plate: Plate?, version: Int, onSavePlate: (Plate?) -> Unit, onChanged: () -> Unit) {
    var picking by remember { mutableStateOf<String?>(null) }
    if (plate == null) PaperCard(stringResource(R.string.plate_title)) {
        Text(stringResource(R.string.fee_needs_state), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        PlateForm(null, onSavePlate)
    }
    PaperCard((plate?.state?.feeName ?: stringResource(R.string.menu_fee)).uppercase()) {
        DateRow(Garage.TENENCIA, stringResource(R.string.fee_date_name), version, System.currentTimeMillis()) { picking = it }
        Text(
            if (plate == null) stringResource(R.string.fee_note_none) else stringResource(R.string.fee_note, plate.state.label, plate.state.feeName.lowercase()),
            color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp),
        )
    }
    PaperDateDialog(picking, { picking = null }, onChanged)
}

/** Verification: automatic from the plate's last digit in the megalópolis calendar; elsewhere a date the driver types. */
@Composable
fun VerifyCard(plate: Plate?, version: Int, onSavePlate: (Plate?) -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf<String?>(null) }
    val now = System.currentTimeMillis()
    if (plate == null) PaperCard(stringResource(R.string.plate_title)) {
        Text(stringResource(R.string.verify_needs_plate), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        PlateForm(null, onSavePlate)
    }
    if (plate == null) return
    PaperCard(stringResource(R.string.verify_title)) {
        val period = remember(version, plate) { CarRules.verifyPeriod(plate, Calendar.getInstance()) }
        val verified = remember(version) { Garage.verified(context) }
        when {
            !plate.state.came -> DateRow(Garage.VERIFY, stringResource(R.string.verify_date_name), version, now) { picking = it }
            plate.holo == Holo.H00 -> PaperRow(stringResource(R.string.paper_verify), stringResource(R.string.verify_h00), false, null) {}
            period != null -> {
                val done = verified == period.id
                val open = now >= period.startsAt
                val text = when {
                    done -> stringResource(R.string.verify_done, shortDate(period.endsAt))
                    open -> stringResource(R.string.verify_open, shortDate(period.endsAt))
                    else -> stringResource(R.string.verify_next, shortDate(period.startsAt), shortDate(period.endsAt))
                }
                val warn = open && !done && period.endsAt - now <= 15 * DAY
                PaperRow(stringResource(R.string.verify_period_name, plate.digit), text, warn, if (open) stringResource(if (done) R.string.verify_undo else R.string.verify_mark) else null) {
                    Garage.setVerified(context, if (done) null else period.id); onChanged()
                }
            }
        }
        Text(
            stringResource(if (plate.state.came) R.string.verify_note_came else R.string.verify_note_other, plate.state.label),
            color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp),
        )
    }
    // The plate lives here too, so a driver outside CDMX/Edomex (no Hoy No Circula page) can still change it.
    PaperCard(stringResource(R.string.plate_title)) { PlateForm(plate, onSavePlate) }
    PaperDateDialog(picking, { picking = null }, onChanged)
}

@Composable
private fun PaperDateDialog(key: String?, onDone: () -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    if (key == null) return
    DateDialog(Garage.paper(context, key).takeIf { it > 0 } ?: System.currentTimeMillis(), future = true, onDismiss = onDone) {
        Garage.savePaper(context, key, it); onDone(); onChanged()
    }
}

/** A paper with an expiry: the date itself is the field (tap to pick it); amber 15 days before. */
@Composable
private fun DateRow(key: String, name: String, version: Int, now: Long, onPick: (String) -> Unit) {
    val context = LocalContext.current
    val at = remember(version) { Garage.paper(context, key) }
    val left = Math.floorDiv(at - now, DAY)
    val warn = at > 0 && left <= 15
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(name, color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        Text(
            when {
                at <= 0 -> stringResource(R.string.paper_pick_date)
                left < 0 -> stringResource(R.string.paper_expired, shortDate(at))
                else -> stringResource(R.string.paper_until, shortDate(at))
            },
            color = if (warn) Dash.Amber else if (at <= 0) Dash.Muted else Dash.Text,
            fontSize = 16.sp,
            modifier = Modifier.padding(top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .border(1.dp, if (warn) Dash.Amber else Dash.TileBorder, RoundedCornerShape(10.dp))
                .clickable { onPick(key) }.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PaperRow(name: String, text: String, warn: Boolean, action: String?, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(text, color = if (warn) Dash.Amber else Dash.Muted, style = MaterialTheme.typography.bodyMedium)
        }
        if (action != null) DashLink(action, onAction)
    }
}

/** Tyre pressure: the check is one tap, and every check stays in the history with the days between them. */
@Composable
fun TiresCard(version: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    val checks = remember(version) { Garage.pressureChecks(context) }
    val at = checks.lastOrNull() ?: 0L
    val days = if (at > 0) ((System.currentTimeMillis() - at) / DAY).toInt() else -1
    PaperCard(stringResource(R.string.tires_title)) {
        val text = when {
            at <= 0 -> stringResource(R.string.tires_empty)
            days >= Garage.PRESSURE_DAYS -> stringResource(R.string.tires_due)
            else -> stringResource(R.string.tires_ok, shortDate(at), Garage.PRESSURE_DAYS - days)
        }
        Text(text, color = if (days >= Garage.PRESSURE_DAYS) Dash.Amber else Dash.Text, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.tires_rotate), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        GlowButton(stringResource(R.string.tires_checked), {
            Garage.addPressureCheck(context, System.currentTimeMillis())
            android.widget.Toast.makeText(context, context.getString(R.string.tires_saved), android.widget.Toast.LENGTH_SHORT).show()
            onChanged()
        })
    }
    if (checks.isNotEmpty()) PaperCard(stringResource(R.string.tires_history)) {
        Garage.averageGapDays(checks)?.let {
            Text(stringResource(R.string.tires_every, it), color = Dash.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
        }
        checks.indices.reversed().forEach { i ->
            val gap = if (i > 0) ((checks[i] - checks[i - 1]) / DAY).toInt() else null
            var ask by remember(checks[i]) { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(shortDate(checks[i]), color = Dash.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(
                    gap?.let { stringResource(R.string.tires_gap, it) } ?: stringResource(R.string.tires_first),
                    color = if (gap != null && gap > Garage.PRESSURE_DAYS + 7) Dash.Amber else Dash.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("✕", color = Dash.Muted, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { ask = true }.padding(8.dp))
            }
            if (ask) AlertDialog(
                onDismissRequest = { ask = false },
                title = { Text(stringResource(R.string.tires_remove)) },
                confirmButton = { TextButton({ ask = false; Garage.removePressureCheck(context, checks[i]); onChanged() }) { Text(stringResource(R.string.garage_remove)) } },
                dismissButton = { TextButton({ ask = false }) { Text(stringResource(android.R.string.cancel)) } },
            )
        }
    }
}

/** State, last digit and holograma, right on the page; nothing else of the plate is asked or kept. */
@Composable
fun PlateForm(plate: Plate?, onSave: (Plate?) -> Unit) {
    var digit by remember(plate) { mutableStateOf(plate?.digit ?: -1) }
    var holo by remember(plate) { mutableStateOf(plate?.holo) }
    var state by remember(plate) { mutableStateOf(plate?.state) }
    var pickingState by remember { mutableStateOf(false) }
    // The holograma only matters where there is Hoy No Circula or the megalópolis calendar.
    val needsHolo = state?.came == true
    Text(stringResource(R.string.plate_state), color = Dash.Text, style = MaterialTheme.typography.bodyMedium)
    Text(
        state?.label ?: stringResource(R.string.plate_state_pick),
        color = if (state == null) Dash.Muted else Dash.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, Dash.TileBorder, RoundedCornerShape(10.dp))
            .clickable { pickingState = true }.padding(horizontal = 12.dp, vertical = 10.dp),
    )
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.plate_digit), color = Dash.Text, style = MaterialTheme.typography.bodyMedium)
    listOf(0..4, 5..9).forEach { range ->
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            range.forEach { d -> Chip(d.toString(), digit == d, Modifier.weight(1f)) { digit = d } }
        }
    }
    if (needsHolo) {
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.plate_holo), color = Dash.Text, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Holo.entries.forEach { h -> Chip(h.label, holo == h, Modifier.weight(1f)) { holo = h } }
        }
    }
    Text(stringResource(R.string.plate_private), color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
    Spacer(Modifier.height(12.dp))
    val ok = state != null && digit in 0..9 && (!needsHolo || holo != null)
    val new = if (ok) Plate(digit, if (needsHolo) holo!! else holo ?: Holo.H1, state!!) else null
    val changed = new != null && new != plate
    GlowButton(stringResource(R.string.plate_save), { if (changed) onSave(new) }, Modifier.alpha(if (changed) 1f else 0.4f))
    if (plate != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        DashLink(stringResource(R.string.plate_remove)) { onSave(null) }
    }
    if (pickingState) AlertDialog(
        onDismissRequest = { pickingState = false },
        title = { Text(stringResource(R.string.plate_state)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                MxState.entries.forEach { st ->
                    Text(
                        st.label, color = if (st == state) Dash.Blue else Dash.Text, fontWeight = if (st == state) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { state = st; pickingState = false }.padding(vertical = 10.dp, horizontal = 6.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton({ pickingState = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
internal fun Chip(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            // At least 40 dp, taller when the words need two lines (long names, or big text on the phone).
            .heightIn(min = 40.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Dash.Blue else Color.Transparent)
            .border(1.dp, if (selected) Dash.Blue else Dash.TileBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (selected) Color.White else Dash.Text, fontWeight = FontWeight.Bold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateDialog(initial: Long, future: Boolean, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                // The picker answers in UTC midnight; noon keeps it on the same day in any time zone.
                state.selectedDateMillis?.let { v ->
                    val day = v + 12 * 3_600_000L
                    onPick(if (future) day else day.coerceAtMost(System.currentTimeMillis()))
                }
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    ) { DatePicker(state) }
}

/**
 * The insurance policy, kept on the phone for the day it's needed: PDF or photos (front, back...), opened with
 * whatever the phone uses for them, and the insurer's phone for accidents one tap away.
 */
@Composable
fun PolicyCard(version: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    val files = remember(version) { Garage.policyFiles(context) }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        Garage.addPolicy(context, uri)
            .onSuccess { android.widget.Toast.makeText(context, context.getString(R.string.policy_saved), android.widget.Toast.LENGTH_SHORT).show() }
            .onFailure { android.widget.Toast.makeText(context, context.getString(R.string.policy_failed), android.widget.Toast.LENGTH_LONG).show() }
        onChanged()
    }
    var phone by remember(version) { mutableStateOf(Garage.insurerPhone(context)) }
    PaperCard(stringResource(R.string.policy_title)) {
        if (files.isEmpty()) {
            Text(stringResource(R.string.policy_empty), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
        } else {
            files.forEachIndexed { i, f ->
                var ask by remember(f) { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(if (f.extension == "pdf") R.string.policy_pdf else R.string.policy_photo, i + 1),
                        color = Dash.Blue, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { openFile(context, f) }.padding(vertical = 8.dp),
                    )
                    Text("✕", color = Dash.Muted, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { ask = true }.padding(8.dp))
                }
                if (ask) AlertDialog(
                    onDismissRequest = { ask = false },
                    title = { Text(stringResource(R.string.policy_remove)) },
                    confirmButton = { TextButton({ ask = false; Garage.removePolicy(f); onChanged() }) { Text(stringResource(R.string.garage_remove)) } },
                    dismissButton = { TextButton({ ask = false }) { Text(stringResource(android.R.string.cancel)) } },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(if (files.isEmpty()) R.string.policy_add else R.string.policy_add_more),
            color = Dash.Blue, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(25.dp)).border(1.5.dp, Dash.Blue, RoundedCornerShape(25.dp))
                .clickable { pick.launch(arrayOf("application/pdf", "image/*")) }.padding(vertical = 14.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                androidx.compose.material3.OutlinedTextField(
                    phone, { v -> phone = v.filter { it.isDigit() || it in "+ -" }.take(20) },
                    label = { Text(stringResource(R.string.policy_phone)) }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val saved = Garage.insurerPhone(context)
            when {
                phone.trim() != saved -> DashLink(stringResource(R.string.garage_save)) { Garage.setInsurerPhone(context, phone); onChanged() }
                saved.isNotEmpty() -> DashLink(stringResource(R.string.policy_call)) {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:$saved"))) }
                }
            }
        }
        Text(stringResource(R.string.policy_private), color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    }
}

internal fun openFile(context: Context, file: java.io.File) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val type = if (file.extension == "pdf") "application/pdf" else "image/*"
    val view = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, type)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(view) }
        .onFailure { android.widget.Toast.makeText(context, context.getString(R.string.policy_no_viewer), android.widget.Toast.LENGTH_LONG).show() }
}

/** At the top of Seguro: what is kept here never leaves the phone, said before anyone uploads a policy. */
@Composable
fun OnPhoneNotice() {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(16.dp)).background(Dash.Tile)
            .border(1.dp, Dash.Blue.copy(alpha = 0.6f), RoundedCornerShape(16.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Lock, contentDescription = null, tint = Dash.Blue)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.on_phone_title), color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.on_phone_body), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
