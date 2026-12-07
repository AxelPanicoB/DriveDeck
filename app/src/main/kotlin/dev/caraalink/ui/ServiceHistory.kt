package dev.caraalink.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.caraalink.R
import dev.caraalink.settings.Garage
import dev.caraalink.settings.ServiceJob
import dev.caraalink.ui.theme.Dash

@Composable
internal fun jobName(j: ServiceJob): String = stringResource(
    when (j) {
        ServiceJob.MAINTENANCE -> R.string.job_maintenance
        ServiceJob.OIL -> R.string.job_oil
        ServiceJob.BRAKES -> R.string.job_brakes
        ServiceJob.TIRES -> R.string.job_tires
        ServiceJob.ALIGNMENT -> R.string.job_alignment
        ServiceJob.BATTERY -> R.string.job_battery
        ServiceJob.OTHER -> R.string.job_other
    },
)

/** Every visit to the shop, newest first, with what it cost and its invoice: the proof the warranty asks for. */
@Composable
fun ServiceHistoryCard(version: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    val log = remember(version) { Garage.serviceLog(context) }
    if (log.isEmpty()) return
    Card(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Dash.Tile),
        border = BorderStroke(1.dp, Dash.TileBorder),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.service_history), color = Dash.Muted, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
            val spent = log.mapNotNull { it.cost }.sum()
            if (spent > 0) {
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.service_spent, money(spent, cents = false)), color = Dash.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            log.reversed().forEach { r ->
                var ask by remember(r) { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            listOfNotNull(date(context, r.at), r.km.takeIf { it > 0 }?.let { km(it) }).joinToString(" · "),
                            color = Dash.Muted, style = MaterialTheme.typography.bodySmall,
                        )
                        Text(r.jobs.sortedBy { it.ordinal }.map { jobName(it) }.joinToString(", "), color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        val extra = listOfNotNull(r.cost?.let { money(it, cents = false) }, r.place.takeIf { it.isNotBlank() }).joinToString(" · ")
                        if (extra.isNotEmpty()) Text(extra, color = Dash.Muted, style = MaterialTheme.typography.bodyMedium)
                        r.files.forEach { name ->
                            val f = java.io.File(Garage.serviceDir(context), name)
                            if (f.exists()) Text(
                                stringResource(R.string.service_invoice_open), color = Dash.Blue, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { openFile(context, f) }.padding(vertical = 6.dp),
                            )
                        }
                    }
                    Text("✕", color = Dash.Muted, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { ask = true }.padding(8.dp))
                }
                if (ask) AlertDialog(
                    onDismissRequest = { ask = false },
                    title = { Text(stringResource(R.string.service_remove)) },
                    text = { Text(stringResource(R.string.service_remove_body)) },
                    confirmButton = { TextButton({ ask = false; Garage.removeServiceRecord(context, r); onChanged() }) { Text(stringResource(R.string.garage_remove)) } },
                    dismissButton = { TextButton({ ask = false }) { Text(stringResource(android.R.string.cancel)) } },
                )
            }
        }
    }
}
