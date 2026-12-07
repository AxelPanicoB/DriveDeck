package dev.caraalink.ui

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.caraalink.R
import dev.caraalink.settings.FuelFill
import dev.caraalink.settings.Garage
import dev.caraalink.settings.Tank
import dev.caraalink.ui.theme.Dash
import java.text.DateFormatSymbols

/** Every fill-up, km/l tank by tank and month by month, so the driver sees when the car starts using more. */
@Composable
fun FuelHistoryScreen(fills: List<FuelFill>, onBack: () -> Unit, onRemove: (FuelFill) -> Unit) {
    val context = LocalContext.current
    val tanks = remember(fills) { Garage.tanks(fills) }
    val months = remember(fills) { Garage.months(fills) }
    val names = remember { DateFormatSymbols.getInstance().months }
    SubScreen(stringResource(R.string.fuel_history), onBack) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            HistoryCard(stringResource(R.string.fuel_history_chart)) {
                if (tanks.size < 2) {
                    Text(stringResource(R.string.fuel_history_few), color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
                } else {
                    TankChart(tanks.takeLast(CHART_TANKS))
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.fuel_history_chart_note), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            // Where and with what the car goes further: only stations with a name, best km/l first.
            val stations = remember(fills) { Garage.byStation(tanks) }
            if (stations.isNotEmpty()) HistoryCard(stringResource(R.string.fuel_stations_title)) {
                val fair = stations.filter { it.tanks >= Garage.STATION_MIN_TANKS }
                val cheapest = fair.filter { it.costPerKm != null }.minByOrNull { it.costPerKm!! }
                stations.forEachIndexed { i, st ->
                    val top = i == 0 && fair.size >= 2 && st.tanks >= Garage.STATION_MIN_TANKS
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(st.name, color = if (top) Dash.Cyan else Dash.Text, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(
                                    context.resources.getQuantityString(R.plurals.fuel_tanks, st.tanks, st.tanks),
                                    st.costPerKm?.let { stringResource(R.string.fuel_per_km, money(it)) },
                                    if (fair.size >= 2 && st == cheapest) stringResource(R.string.fuel_cheapest) else null,
                                ).joinToString(" · "),
                                color = Dash.Muted, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Text("${one(st.kmPerLiter)} km/l", color = if (top) Dash.Cyan else Dash.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Text(stringResource(R.string.fuel_stations_note, Garage.STATION_MIN_TANKS), color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
            val grades = remember(fills) { Garage.byGrade(tanks) }
            if (grades.size >= 2) HistoryCard(stringResource(R.string.fuel_grades_title)) {
                grades.entries.sortedByDescending { it.value.kmPerLiter }.forEach { (g, st) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(gradeName(g), color = Dash.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(
                            listOfNotNull("${one(st.kmPerLiter)} km/l", st.costPerKm?.let { stringResource(R.string.fuel_per_km, money(it)) }).joinToString(" · "),
                            color = Dash.Text, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Text(stringResource(R.string.fuel_grades_note), color = Dash.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
            HistoryCard(stringResource(R.string.fuel_history_months)) {
                months.forEach { m ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${names[m.month].replaceFirstChar { it.titlecase() }} ${m.year}", color = Dash.Text, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Text(
                            listOfNotNull(m.kmPerLiter?.let { "${one(it)} km/l" }, "${one(m.liters)} L", money(m.paid, cents = false)).joinToString(" · "),
                            color = Dash.Muted, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            HistoryCard(stringResource(R.string.fuel_history_all)) {
                fills.sortedByDescending { it.odometer }.forEach { f ->
                    Text(km(f.odometer), color = Dash.Muted, fontSize = 11.sp)
                    FillRow(context, f) { onRemove(f) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                    DashLink(stringResource(R.string.fuel_history_share)) {
                        val csv = buildString {
                            appendLine("fecha,kilometraje,litros,pagado,tanque_lleno,gasolina,gasolinera")
                            fills.sortedBy { it.odometer }.forEach {
                                appendLine("${android.text.format.DateFormat.format("yyyy-MM-dd", it.at)},${it.odometer},${it.liters},${it.paid},${if (it.full) "si" else "no"},${it.grade?.name?.lowercase().orEmpty()},\"${it.station.replace("\"", "\"\"")}\"")
                            }
                        }
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, csv)
                            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.fuel_history))
                        runCatching { context.startActivity(Intent.createChooser(send, null)) }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private const val CHART_TANKS = 12

@Composable
private fun HistoryCard(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Dash.Tile),
        border = BorderStroke(1.dp, Dash.TileBorder),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

/** One bar per tank, its km/l on top; the dashed line is the average. Bars well under it are amber. */
@Composable
private fun TankChart(tanks: List<Tank>) {
    val avg = tanks.sumOf { it.km } / tanks.sumOf { it.liters }
    val top = tanks.maxOf { it.kmPerLiter } * 1.1
    Row(Modifier.fillMaxWidth()) {
        tanks.forEach { t ->
            Text(one(t.kmPerLiter), color = Dash.Muted, fontSize = 10.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
    Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        val slot = size.width / tanks.size
        val barW = slot * 0.6f
        tanks.forEachIndexed { i, t ->
            val h = (t.kmPerLiter / top * size.height).toFloat()
            val low = t.kmPerLiter < avg * (1 - Garage.DROP_WARN)
            drawRoundRect(
                if (low) Dash.Amber else Dash.Blue,
                topLeft = Offset(i * slot + (slot - barW) / 2, size.height - h),
                size = Size(barW, h),
                cornerRadius = CornerRadius(6f, 6f),
            )
        }
        val y = (size.height - avg / top * size.height).toFloat()
        drawLine(Dash.Text, Offset(0f, y), Offset(size.width, y), strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)))
    }
    Spacer(Modifier.height(4.dp))
    Text(stringResource(R.string.fuel_history_avg, one(avg)), color = Dash.Text, style = MaterialTheme.typography.bodyMedium)
}
