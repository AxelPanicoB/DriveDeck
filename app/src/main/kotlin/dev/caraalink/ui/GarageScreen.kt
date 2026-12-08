package dev.caraalink.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.caraalink.R
import dev.caraalink.service.CarReminders
import dev.caraalink.settings.FuelFill
import dev.caraalink.settings.Garage
import dev.caraalink.settings.ServiceDue
import dev.caraalink.settings.ServiceJob
import dev.caraalink.settings.ServicePlan
import dev.caraalink.settings.ServiceRecord
import dev.caraalink.ui.theme.Dash
import dev.caraalink.settings.feeName
import java.text.NumberFormat
import java.util.Locale

/** One page of the side menu; null shows them all (a reminder notification opens that). */
enum class GarageSection(val title: Int) {
    SERVICE(R.string.menu_service), FUEL(R.string.menu_fuel), HNC(R.string.menu_hnc),
    INSURANCE(R.string.menu_insurance), FEE(R.string.menu_fee), VERIFY(R.string.menu_verify), TIRES(R.string.menu_tires)
}

/** The page title; the yearly payment takes the name it has in the driver's state. */
fun sectionTitle(context: android.content.Context, section: GarageSection): String =
    if (section == GarageSection.FEE) Garage.plate(context)?.state?.feeName ?: context.getString(section.title)
    else context.getString(section.title)

/** "Mi carro": next service and fuel use, from what the driver types in. Nothing here leaves the phone. */
@Composable
fun GarageScreen(onBack: () -> Unit, section: GarageSection? = null) {
    val context = LocalContext.current
    fun shows(s: GarageSection) = section == s || (section == null && s in visibleSections(context))
    var version by remember { mutableIntStateOf(0) } // bumped after every change, to read the prefs again
    val plan = remember(version) { Garage.service(context) }
    val due = remember(version) { Garage.due(context) }
    val fills = remember(version) { Garage.fills(context) }
    val stats = remember(version) { Garage.stats(fills, System.currentTimeMillis()) }
    val lastKm = remember(version) { Garage.readings(context).maxByOrNull { it.first }?.second }
    val plate = remember(version) { Garage.plate(context) }
    fun changed() { version++; CarReminders.check(context) }
    var showHistory by remember { mutableStateOf(false) }
    if (showHistory) {
        androidx.activity.compose.BackHandler { showHistory = false }
        FuelHistoryScreen(fills, onBack = { showHistory = false }) { Garage.removeFill(context, it); changed() }
        return
    }

    SubScreen(remember(version, section) { section?.let { sectionTitle(context, it) } } ?: stringResource(R.string.garage_title), onBack) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (shows(GarageSection.HNC)) HncCard(plate) { Garage.savePlate(context, it); changed() }
            // --- service ---
            if (shows(GarageSection.SERVICE)) {
                if (plan != null && due != null) GarageCard {
                    Text(stringResource(R.string.garage_service), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(dueTitle(context, due), color = if (due.overdue || due.soon) Dash.Amber else Dash.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(dueDetail(context, due), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.garage_service_last, date(context, plan.lastAt), km(plan.lastKm), plan.everyMonths, km(plan.everyKm)),
                        color = Dash.Muted, style = MaterialTheme.typography.bodySmall,
                    )
                    Text(stringResource(R.string.garage_tires_rotate_short), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
                }
                GarageCard {
                    Text(stringResource(if (plan == null) R.string.service_form_first else R.string.service_form_new), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(6.dp))
                    if (plan == null) Text(stringResource(R.string.garage_service_empty), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
                    ServiceForm(plan, lastKm) { newPlan, record, invoice ->
                        // The history first: before it existed the last service was only in the plan.
                        val files = invoice?.let { Garage.addServiceFile(context, it).getOrNull()?.name }
                        if (invoice != null && files == null) android.widget.Toast.makeText(context, context.getString(R.string.policy_failed), android.widget.Toast.LENGTH_LONG).show()
                        Garage.addServiceRecord(context, record.copy(files = listOfNotNull(files)))
                        newPlan?.let { Garage.saveService(context, it) }
                        android.widget.Toast.makeText(context, context.getString(R.string.service_saved), android.widget.Toast.LENGTH_SHORT).show()
                        changed()
                    }
                }
                ServiceHistoryCard(version) { changed() }
                if (plan != null) GarageCard {
                    Text(stringResource(R.string.odometer_title), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(6.dp))
                    OdometerForm(lastKm) {
                        Garage.noteOdometer(context, it)
                        android.widget.Toast.makeText(context, context.getString(R.string.odometer_saved), android.widget.Toast.LENGTH_SHORT).show()
                        changed()
                    }
                }
            }
            // --- fuel: the new fill-up right there, then the figures ---
            if (shows(GarageSection.FUEL)) GarageCard {
                Text(stringResource(R.string.fuel_new), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
                Spacer(Modifier.height(4.dp))
                FillForm(lastKm, fills) {
                    Garage.addFill(context, it)
                    android.widget.Toast.makeText(context, context.getString(R.string.fuel_saved), android.widget.Toast.LENGTH_SHORT).show()
                    changed()
                }
            }
            if (shows(GarageSection.FUEL)) GarageCard {
                Text(stringResource(R.string.garage_fuel), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
                Spacer(Modifier.height(8.dp))
                if (stats.avgKmPerLiter == null) {
                    Text(
                        stringResource(if (fills.isEmpty()) R.string.garage_fuel_empty else R.string.garage_fuel_one_more),
                        color = Dash.Text, style = MaterialTheme.typography.bodyLarge,
                    )
                } else {
                    Row(Modifier.fillMaxWidth()) {
                        Figure(Modifier.weight(1f), one(stats.avgKmPerLiter), stringResource(R.string.garage_fuel_avg))
                        Figure(Modifier.weight(1f), stats.lastKmPerLiter?.let(::one) ?: "–", stringResource(R.string.garage_fuel_last))
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Figure(Modifier.weight(1f), stats.costPerKm?.let { money(it) } ?: "–", stringResource(R.string.garage_fuel_per_km))
                        Figure(Modifier.weight(1f), money(stats.spent30Days, cents = false), stringResource(R.string.garage_fuel_month))
                    }
                }
                // Where the car does better, once two stations have enough tanks to compare.
                val best = remember(version) { Garage.byStation(Garage.tanks(fills)).filter { it.tanks >= Garage.STATION_MIN_TANKS } }
                if (best.size >= 2) {
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.fuel_best_station, best.first().name, one(best.first().kmPerLiter)), color = Dash.Cyan, style = MaterialTheme.typography.bodyMedium)
                }
                val drop = remember(version) { Garage.drop(Garage.tanks(fills)) }
                if (drop != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.fuel_drop, (drop * 100).toInt()), color = Dash.Amber, style = MaterialTheme.typography.bodyMedium)
                }
                if (fills.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    fills.takeLast(3).reversed().forEach { f -> FillRow(context, f) { Garage.removeFill(context, f); changed() } }
                    Spacer(Modifier.height(12.dp))
                    OutlinePill(stringResource(R.string.fuel_history_button)) { showHistory = true }
                }
            }
            if (shows(GarageSection.INSURANCE)) InsuranceCard(version) { changed() }
            if (shows(GarageSection.FEE)) FeeCard(plate, version, onSavePlate = { Garage.savePlate(context, it); changed() }) { changed() }
            if (shows(GarageSection.VERIFY)) VerifyCard(plate, version, onSavePlate = { Garage.savePlate(context, it); changed() }) { changed() }
            if (shows(GarageSection.TIRES)) TiresCard(version) { changed() }
            Text(
                stringResource(R.string.garage_private),
                color = Dash.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }

}

@Composable
private fun GarageCard(content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Dash.Tile),
        border = BorderStroke(1.dp, Dash.TileBorder),
    ) { Column(Modifier.padding(16.dp)) { content() } }
}

@Composable
private fun Figure(modifier: Modifier, value: String, label: String) {
    Column(modifier) {
        Text(value, color = Dash.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun gradeName(g: dev.caraalink.settings.FuelGrade): String = stringResource(
    when (g) {
        dev.caraalink.settings.FuelGrade.REGULAR -> R.string.fuel_grade_regular
        dev.caraalink.settings.FuelGrade.PREMIUM -> R.string.fuel_grade_premium
        dev.caraalink.settings.FuelGrade.DIESEL -> R.string.fuel_grade_diesel
    },
)

@Composable
internal fun FillRow(context: Context, f: FuelFill, onRemove: () -> Unit) {
    var ask by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(date(context, f.at), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(88.dp))
        Text(
            listOfNotNull(
                "${one(f.liters)} L · ${money(f.paid, cents = false)}",
                f.grade?.let { gradeName(it) },
                f.station.takeIf { it.isNotBlank() },
                if (f.full) null else stringResource(R.string.garage_fill_partial),
            ).joinToString(" · "),
            color = Dash.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
        )
        Text("✕", color = Dash.Muted, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { ask = true }.padding(8.dp))
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(stringResource(R.string.garage_fill_remove)) },
        confirmButton = { TextButton({ ask = false; onRemove() }) { Text(stringResource(R.string.garage_remove)) } },
        dismissButton = { TextButton({ ask = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun NumberField(label: String, value: String, decimal: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, { v -> onChange(v.filter { it.isDigit() || (decimal && (it == '.' || it == ',')) }) },
        label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

private fun num(s: String) = s.replace(',', '.').toDoubleOrNull()

/** The fill-up form, on the page itself: odometer, litres, paid, full tank, and Save. Clears itself after saving. */
@Composable
private fun FillForm(lastKm: Int?, fills: List<FuelFill>, onSave: (FuelFill) -> Unit) {
    var odo by remember { mutableStateOf("") }
    var liters by remember { mutableStateOf("") }
    var paid by remember { mutableStateOf("") }
    var full by remember { mutableStateOf(true) }
    // Most people put the same in every time: start from the last one.
    val lastFill = fills.maxByOrNull { it.at }
    var grade by remember(lastFill) { mutableStateOf(lastFill?.grade) }
    var station by remember(lastFill) { mutableStateOf("") }
    val known = remember(fills) { Garage.stations(fills) }
    val o = odo.toIntOrNull()
    val ok = o != null && o > 0 && (num(liters) ?: 0.0) > 0 && (num(paid) ?: 0.0) > 0
    NumberField(stringResource(R.string.garage_odometer) + (lastKm?.let { " (> ${km(it)})" } ?: ""), odo) { odo = it }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) { NumberField(stringResource(R.string.garage_liters), liters, decimal = true) { liters = it } }
        Column(Modifier.weight(1f)) { NumberField(stringResource(R.string.garage_paid), paid, decimal = true) { paid = it } }
    }
    Text(stringResource(R.string.fuel_grade), color = Dash.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        dev.caraalink.settings.FuelGrade.entries.forEach { g -> Chip(gradeName(g), grade == g, Modifier.weight(1f)) { grade = if (grade == g) null else g } }
    }
    OutlinedTextField(
        station, { station = it.take(40) },
        label = { Text(stringResource(R.string.fuel_station)) }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    // Where they filled before, one tap away, so the same station is always spelled the same.
    val suggestions = known.filter { station.isBlank() || (it.contains(station.trim(), ignoreCase = true) && !it.equals(station.trim(), ignoreCase = true)) }.take(4)
    if (suggestions.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        suggestions.forEach { name ->
            Text(
                name, color = Dash.Blue, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.clip(RoundedCornerShape(18.dp)).border(1.dp, Dash.Blue, RoundedCornerShape(18.dp)).clickable { station = name }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Text(stringResource(R.string.garage_fill_full), color = Dash.Text, modifier = Modifier.weight(1f))
        Switch(full, { full = it })
    }
    Text(stringResource(R.string.garage_fill_full_why), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(12.dp))
    GlowButton(stringResource(R.string.fuel_save), {
        if (ok) {
            onSave(FuelFill(System.currentTimeMillis(), o!!, num(liters)!!, num(paid)!!, full, grade, station.trim()))
            odo = ""; liters = ""; paid = ""; full = true; station = ""
        }
    }, Modifier.alpha(if (ok) 1f else 0.4f))
}

/** A secondary action: an outlined pill under the main one. */
@Composable
private fun OutlinePill(text: String, onClick: () -> Unit) {
    androidx.compose.foundation.layout.Box(
        Modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(25.dp))
            .border(1.5.dp, Dash.Blue, RoundedCornerShape(25.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Dash.Blue, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
}

/** Today's km, typed straight on the page. */
@Composable
private fun OdometerForm(lastKm: Int?, onSave: (Int) -> Unit) {
    var odo by remember { mutableStateOf("") }
    val o = odo.toIntOrNull()
    val ok = o != null && o > 0
    Text(stringResource(R.string.garage_odometer_why), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
    NumberField(stringResource(R.string.garage_odometer) + (lastKm?.let { " (> ${km(it)})" } ?: ""), odo) { odo = it }
    Spacer(Modifier.height(8.dp))
    GlowButton(stringResource(R.string.odometer_save), { if (ok) { onSave(o!!); odo = "" } }, Modifier.alpha(if (ok) 1f else 0.4f))
}

/** A service, on the page: date (today unless changed), km, and how often the maker asks for it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServiceForm(plan: ServicePlan?, lastKm: Int?, onSave: (ServicePlan?, ServiceRecord, android.net.Uri?) -> Unit) {
    val context = LocalContext.current
    var jobs by remember(plan) { mutableStateOf(setOf(ServiceJob.MAINTENANCE)) }
    var cost by remember(plan) { mutableStateOf("") }
    var place by remember(plan) { mutableStateOf("") }
    var invoice by remember(plan) { mutableStateOf<android.net.Uri?>(null) }
    val pickInvoice = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { invoice = it ?: invoice }
    var at by remember(plan) { mutableStateOf(System.currentTimeMillis()) }
    var odo by remember(plan, lastKm) { mutableStateOf(lastKm?.toString() ?: "") }
    // The driver's brand decides the first numbers; after that, whatever they saved.
    val car = remember { dev.caraalink.settings.CarProfile.get(context) }
    val schedule = remember(car) { dev.caraalink.settings.ServiceSchedule.forBrand(car?.brandId) }
    var months by remember(plan) { mutableStateOf((plan?.everyMonths ?: schedule.months).toString()) }
    var every by remember(plan) { mutableStateOf((plan?.everyKm ?: schedule.km).toString()) }
    var picking by remember { mutableStateOf(false) }
    val m = months.toIntOrNull()
    val e = every.toIntOrNull()
    val maintenance = ServiceJob.MAINTENANCE in jobs
    val ok = jobs.isNotEmpty() && (!maintenance || (m != null && m in 1..36 && e != null && e in 1_000..100_000))
    // What was done: several at once (the scheduled service plus brakes, say).
    Text(stringResource(R.string.service_jobs), color = Dash.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
    ServiceJob.entries.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            pair.forEach { j -> Chip(jobName(j), j in jobs, Modifier.weight(1f)) { jobs = if (j in jobs) jobs - j else jobs + j } }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    Text(stringResource(R.string.garage_service_when), color = Dash.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
    Text(
        date(context, at), color = Dash.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, Dash.TileBorder, RoundedCornerShape(10.dp))
            .clickable { picking = true }.padding(horizontal = 12.dp, vertical = 10.dp),
    )
    NumberField(stringResource(R.string.garage_service_km), odo) { odo = it }
    NumberField(stringResource(R.string.service_cost), cost, decimal = true) { cost = it }
    OutlinedTextField(
        place, { place = it.take(40) }, label = { Text(stringResource(R.string.service_place)) }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
    if (maintenance) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) { NumberField(stringResource(R.string.garage_every_months), months) { months = it } }
            Column(Modifier.weight(1f)) { NumberField(stringResource(R.string.garage_every_km), every) { every = it } }
        }
        Text(scheduleNote(context, schedule, car?.brand?.name), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
    } else {
        Text(stringResource(R.string.service_not_maintenance), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
    }
    Spacer(Modifier.height(10.dp))
    OutlinePill(stringResource(if (invoice == null) R.string.service_invoice_add else R.string.service_invoice_ready)) {
        pickInvoice.launch(arrayOf("application/pdf", "image/*"))
    }
    Spacer(Modifier.height(10.dp))
    GlowButton(stringResource(R.string.service_save), {
        if (ok) {
            val km = odo.toIntOrNull() ?: 0
            val record = ServiceRecord(at, km, jobs, num(cost)?.takeIf { it > 0 }, place.trim())
            onSave(if (maintenance) ServicePlan(at, km, m!!, e!!) else null, record, invoice)
            jobs = setOf(ServiceJob.MAINTENANCE); cost = ""; place = ""; invoice = null; at = System.currentTimeMillis()
        }
    }, Modifier.alpha(if (ok) 1f else 0.4f))
    if (picking) {
        val state = rememberDatePickerState(initialSelectedDateMillis = at)
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton({
                    // The picker answers in UTC midnight; noon keeps it on the same day in any time zone.
                    state.selectedDateMillis?.let { at = (it.coerceAtMost(System.currentTimeMillis())) + 12 * 3_600_000L }
                    picking = false
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton({ picking = false }) { Text(stringResource(android.R.string.cancel)) } },
        ) { DatePicker(state) }
    }
}

// --- words and numbers ---

private fun scheduleNote(context: Context, s: dev.caraalink.settings.ServiceSchedule, brand: String?): String = when (s) {
    dev.caraalink.settings.ServiceSchedule.GEELY -> context.getString(R.string.schedule_geely)
    dev.caraalink.settings.ServiceSchedule.CHIREY -> context.getString(R.string.schedule_chirey)
    dev.caraalink.settings.ServiceSchedule.CHANGAN -> context.getString(R.string.schedule_changan)
    dev.caraalink.settings.ServiceSchedule.BAIC -> context.getString(R.string.schedule_baic)
    dev.caraalink.settings.ServiceSchedule.OTHER ->
        if (brand != null) context.getString(R.string.schedule_unknown, brand) else context.getString(R.string.schedule_no_car)
}

internal fun dueTitle(context: Context, due: ServiceDue): String = when {
    due.overdue -> context.getString(R.string.garage_due_now)
    due.daysLeft == 0 -> context.getString(R.string.garage_due_today)
    else -> context.resources.getQuantityString(R.plurals.garage_due_in_days, due.daysLeft, due.daysLeft)
}

internal fun dueDetail(context: Context, due: ServiceDue): String = listOfNotNull(
    context.getString(R.string.garage_due_date, date(context, due.dueAt)),
    due.kmLeft?.let {
        if (it >= 0) context.getString(R.string.garage_due_km_left, km(it)) else context.getString(R.string.garage_due_km_over, km(-it))
    },
).joinToString(" · ")

internal fun date(context: Context, t: Long): String =
    DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "d MMM yyyy"), t).toString()

internal fun km(v: Int) = NumberFormat.getIntegerInstance().format(v) + " km"
internal fun one(v: Double) = String.format(Locale.getDefault(), "%.1f", v)
internal fun money(v: Double, cents: Boolean = true): String =
    NumberFormat.getCurrencyInstance(Locale("es", "MX")).apply { if (!cents) maximumFractionDigits = 0 }.format(v)

/** The home screen's line about the car: next service and average use; tap opens "Mi carro". */
@Composable
fun GarageTile(onOpen: () -> Unit) {
    val context = LocalContext.current
    val due = remember { Garage.due(context) }
    val avg = remember { Garage.stats(Garage.fills(context), System.currentTimeMillis()).avgKmPerLiter }
    val hnc = remember { Garage.plate(context)?.let { hncToday(context, it) } }
    val line = listOfNotNull(
        hnc?.takeIf { it.first }?.second,
        due?.let { dueTitle(context, it) },
        avg?.let { stringResource(R.string.garage_tile_avg, one(it)) },
    ).joinToString(" · ").ifEmpty { stringResource(R.string.garage_tile_empty) }
    val warn = (due != null && (due.overdue || due.soon)) || hnc?.first == true
    Spacer(Modifier.height(14.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Dash.Tile)
            .border(1.dp, if (warn) Dash.Amber.copy(alpha = 0.7f) else Dash.TileBorder, RoundedCornerShape(16.dp))
            .clickable(onClick = onOpen)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_car), contentDescription = null, tint = if (warn) Dash.Amber else Dash.Blue)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.garage_title), color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            Text(line, color = if (warn) Dash.Amber else Dash.Muted, style = MaterialTheme.typography.bodyMedium)
        }
        Text("›", color = Dash.Muted, fontSize = 24.sp)
    }
}
