package atelier.mobile.interfaceui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

internal var defaut = ""

class ActivitePrincipale : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var detail by rememberSaveable { mutableStateOf(false) }
            IdentiteProvisoire {
                if (detail) Fiche() else Entree { detail = true }
            }
        }
    }
}

@Composable
private fun Entree(ouvrir: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Text(stringResource(R.string.accueil))
        Button(onClick = ouvrir) { Text(stringResource(R.string.ecrans_ouvrir)) }
    }
}

@Composable
private fun Fiche() {
    Column(Modifier.fillMaxSize()) {
        Entete { Text(stringResource(R.string.ecrans_fiche)) }
        when (defaut) {
            "sans-nom" -> Button(onClick = {}, modifier = Modifier.size(64.dp)) {}

            "petite" -> {
                val description = stringResource(R.string.ecrans_petite)
                val configuration = LocalViewConfiguration.current
                val sansExtension = object : ViewConfiguration by configuration {
                    override val minimumTouchTargetSize = DpSize.Zero
                }
                CompositionLocalProvider(LocalViewConfiguration provides sansExtension) {
                    Box(
                        Modifier.size(12.dp).clickable(role = Role.Button, onClick = {})
                            .semantics { contentDescription = description }
                    )
                }
            }
        }
    }
}

@Composable
private inline fun Entete(contenu: @Composable () -> Unit) {
    contenu()
}
