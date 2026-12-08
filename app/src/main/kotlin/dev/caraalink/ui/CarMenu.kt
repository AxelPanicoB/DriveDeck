package dev.caraalink.ui

import androidx.compose.foundation.verticalScroll
import android.content.Context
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
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.caraalink.R
import dev.caraalink.settings.CarProfile
import dev.caraalink.settings.CarRules
import dev.caraalink.settings.Cars
import dev.caraalink.settings.Garage
import dev.caraalink.settings.Holo
import dev.caraalink.ui.theme.Dash
import java.util.Calendar

/** One line of the side menu: what it says under the title, and whether it needs the driver (amber). */
private data class MenuStatus(val text: String, val warn: Boolean)

private const val DAY = 24 * 60 * 60 * 1000L

private fun status(context: Context, section: GarageSection, now: Long = System.currentTimeMillis()): MenuStatus = when (section) {
    GarageSection.SERVICE -> Garage.due(context, now)?.let { MenuStatus(dueTitle(context, it), it.overdue || it.soon) }
        ?: MenuStatus(context.getString(R.string.menu_service_empty), false)
    GarageSection.FUEL -> Garage.stats(Garage.fills(context), now).avgKmPerLiter
        ?.let { MenuStatus(context.getString(R.string.garage_tile_avg, one(it)), Garage.drop(Garage.tanks(Garage.fills(context))) != null) }
        ?: MenuStatus(context.getString(R.string.menu_fuel_empty), false)
    GarageSection.HNC -> Garage.plate(context)?.takeIf { it.state.hnc }?.let { val (rests, text) = hncToday(context, it, now); MenuStatus(text, rests) }
        ?: MenuStatus(context.getString(R.string.menu_hnc_only), false)
    GarageSection.INSURANCE -> dateStatus(context, Garage.INSURANCE, now) ?: MenuStatus(context.getString(R.string.menu_insurance_empty), false)
    GarageSection.FEE -> dateStatus(context, Garage.TENENCIA, now) ?: MenuStatus(context.getString(R.string.menu_fee_empty), false)
    GarageSection.VERIFY -> {
        val plate = Garage.plate(context)
        when {
            plate == null -> MenuStatus(context.getString(R.string.menu_hnc_empty), false)
            !plate.state.came -> dateStatus(context, Garage.VERIFY, now) ?: MenuStatus(context.getString(R.string.verify_manual_empty), false)
            plate.holo == Holo.H00 -> MenuStatus(context.getString(R.string.verify_h00), false)
            else -> {
                val period = CarRules.verifyPeriod(plate, Calendar.getInstance().apply { timeInMillis = now })
                val due = period != null && now >= period.startsAt && Garage.verified(context) != period.id
                MenuStatus(context.getString(if (due) R.string.verify_notif_title else R.string.menu_verify_auto), due)
            }
        }
    }
    GarageSection.TIRES -> {
        val at = Garage.pressureAt(context)
        val due = at > 0 && now - at >= Garage.PRESSURE_DAYS * DAY
        MenuStatus(context.getString(if (due) R.string.tires_due else R.string.menu_tires_body), due)
    }
}

/** A date the driver typed: when it ends, amber from 15 days before; null when there is none yet. */
private fun dateStatus(context: Context, key: String, now: Long): MenuStatus? {
    val at = Garage.paper(context, key).takeIf { it > 0 } ?: return null
    val date = android.text.format.DateFormat.format(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), "d MMM yyyy"), at).toString()
    return MenuStatus(context.getString(if (at < now) R.string.paper_expired else R.string.menu_date_until, date), at - now <= 15 * DAY)
}

/** Hoy No Circula only exists in CDMX and the Estado de México: elsewhere the page isn't in the menu. */
fun visibleSections(context: Context): List<GarageSection> {
    val plate = Garage.plate(context)
    return GarageSection.entries.filter { it != GarageSection.HNC || plate == null || plate.state.hnc }
}

/** A dot on the menu button when any page needs the driver. */
fun menuNeedsAttention(context: Context): Boolean = visibleSections(context).any { status(context, it).warn }

@Suppress("DEPRECATION")
@Composable
fun CarMenu(onPick: (GarageSection) -> Unit, onCars: () -> Unit) {
    val context = LocalContext.current
    ModalDrawerSheet(drawerContainerColor = Dash.Background, drawerContentColor = Dash.Text) {
        // Scrolls: with the phone sideways the sections don't all fit.
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp)) {
            Text(stringResource(R.string.menu_title), color = Dash.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 12.dp, bottom = 8.dp))
            // Which car all of this is about, and the way to the others.
            val paint = CarProfile.get(context)?.paint
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(16.dp)).background(Dash.Tile)
                    .border(1.dp, Dash.TileBorder, RoundedCornerShape(16.dp)).clickable(onClick = onCars).padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_car), contentDescription = null, tint = paint?.let { Color(it.argb) } ?: Dash.Muted, modifier = Modifier.size(30.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(Cars.name(context, Cars.current(context)), color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(if (Cars.ids(context).size > 1) R.string.menu_cars_switch else R.string.menu_cars_add),
                        color = Dash.Blue, style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            visibleSections(context).forEach { section ->
                val s = status(context, section)
                val icon: Painter = when (section) {
                    GarageSection.SERVICE -> rememberVectorPainter(Icons.Rounded.Build)
                    GarageSection.FUEL -> painterResource(R.drawable.ic_fuel)
                    GarageSection.HNC -> rememberVectorPainter(Icons.Rounded.DateRange)
                    GarageSection.INSURANCE -> rememberVectorPainter(Icons.Rounded.Lock)
                    GarageSection.FEE -> rememberVectorPainter(Icons.Rounded.List)
                    GarageSection.VERIFY -> rememberVectorPainter(Icons.Rounded.CheckCircle)
                    GarageSection.TIRES -> rememberVectorPainter(Icons.Rounded.Refresh)
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onPick(section) }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, contentDescription = null, tint = if (s.warn) Dash.Amber else Dash.Blue, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(sectionTitle(context, section), color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Text(s.text, color = if (s.warn) Dash.Amber else Dash.Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.menu_private), color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 12.dp))
            Text(stringResource(R.string.menu_backup), color = Dash.Blue, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onCars).padding(horizontal = 12.dp, vertical = 10.dp))
        }
    }
}
