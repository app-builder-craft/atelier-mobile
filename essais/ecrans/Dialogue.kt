package atelier.mobile.interfaceui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
internal fun Dialogue(fermer: () -> Unit) {
    AlertDialog(
        onDismissRequest = fermer,
        confirmButton = {
            Button(onClick = fermer) { Text(stringResource(android.R.string.ok)) }
        },
        title = { Text(stringResource(R.string.ecrans_fiche)) }
    )
}
