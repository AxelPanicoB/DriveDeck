package dev.caraalink.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.caraalink.R
import dev.caraalink.settings.AppSettings

@Composable
fun HelpScreen(onBack: () -> Unit, onRunSetup: () -> Unit) {
    val context = LocalContext.current
    SubScreen(stringResource(R.string.help), onBack) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (AppSettings.carApps(context)) {
                Text(
                    stringResource(R.string.dd_help_intro), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp),
                )
                for ((q, a) in DRIVEDECK_HELP) HelpCard(q, a, showMenu = false)
            } else {
                HelpCard(R.string.help_blank_q, R.string.help_blank_a, showMenu = true)
                HelpCard(R.string.help_tap_q, R.string.help_tap_a, showMenu = true)
                HelpCard(R.string.help_ask_q, R.string.help_ask_a, showMenu = false)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    AppSettings.setSetupComplete(context, false)
                    AppSettings.setDevModeConfirmed(context, false)
                    onRunSetup()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.help_setup_again)) }
            Spacer(Modifier.height(4.dp))
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) { SendLogsLink() }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** DriveDeck's questions, most common first. */
private val DRIVEDECK_HELP = listOf(
    R.string.dd_help_black_q to R.string.dd_help_black_a,
    R.string.dd_help_helper_q to R.string.dd_help_helper_a,
    R.string.dd_help_fail_q to R.string.dd_help_fail_a,
    R.string.dd_help_touch_q to R.string.dd_help_touch_a,
    R.string.dd_help_wifi_q to R.string.dd_help_wifi_a,
    R.string.dd_help_pair_q to R.string.dd_help_pair_a,
    R.string.dd_help_allow_q to R.string.dd_help_allow_a,
    R.string.dd_help_why_q to R.string.dd_help_why_a,
    R.string.dd_help_safe_q to R.string.dd_help_safe_a,
    R.string.dd_help_bank_q to R.string.dd_help_bank_a,
    R.string.dd_help_apps_q to R.string.dd_help_apps_a,
    R.string.dd_help_rail_q to R.string.dd_help_rail_a,
    R.string.dd_help_music_q to R.string.dd_help_music_a,
    R.string.dd_help_voice_q to R.string.dd_help_voice_a,
    R.string.dd_help_keyboard_q to R.string.dd_help_keyboard_a,
    R.string.dd_help_narrow_q to R.string.dd_help_narrow_a,
    R.string.dd_help_recents_q to R.string.dd_help_recents_a,
    R.string.help_ask_q to R.string.help_ask_a,
    R.string.dd_help_compat_q to R.string.dd_help_compat_a,
)

@Composable
private fun HelpCard(question: Int, answer: Int, showMenu: Boolean) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = dev.caraalink.ui.theme.Dash.Tile),
        border = androidx.compose.foundation.BorderStroke(1.dp, dev.caraalink.ui.theme.Dash.TileBorder),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(question), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(answer), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (showMenu) {
                Spacer(Modifier.height(12.dp))
                MenuHint(stringResource(R.string.menu_start_server))
            }
        }
    }
}
