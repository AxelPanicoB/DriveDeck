package dev.caraalink.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.caraalink.R
import dev.caraalink.ui.theme.Dash

/** Aviso de privacidad: what stays on the phone, what leaves it and when, in plain words. */
@Composable
fun PrivacyScreen(onBack: () -> Unit) {
    SubScreen(stringResource(R.string.privacy_title), onBack) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                stringResource(R.string.privacy_intro),
                style = MaterialTheme.typography.bodyLarge, color = Dash.Muted,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            )
            Section(R.string.privacy_logs_title, R.string.privacy_logs_body)
            Section(R.string.privacy_logs_sent_title, R.string.privacy_logs_sent_body)
            Section(R.string.privacy_logs_never_title, R.string.privacy_logs_never_body)
            Section(R.string.privacy_logs_path_title, R.string.privacy_logs_path_body)
            Section(R.string.privacy_other_title, R.string.privacy_other_body)
            Section(R.string.privacy_local_title, R.string.privacy_local_body)
            Section(R.string.privacy_garage_title, R.string.privacy_garage_body)
            Section(R.string.privacy_contact_title, R.string.privacy_contact_body)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: Int, body: Int) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Dash.Tile),
        border = BorderStroke(1.dp, Dash.TileBorder),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Dash.Text)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = Dash.Muted)
        }
    }
}
