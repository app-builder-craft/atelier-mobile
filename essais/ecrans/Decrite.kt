package atelier.mobile.interfaceui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import atelier.mobile.android.obtenirService
import atelier.mobile.moteur.Service
import atelier.mobile.pages.PageDecrite

class ActivitePrincipale : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { Contact() }
    }

    @Composable
    private fun Contact() {
        val service by produceState<Service?>(null) { value = obtenirService() }
        IdentiteProvisoire {
            service?.PageDecrite(
                "/contact",
                modifier = Modifier.fillMaxSize(),
                etat = {},
                ouvrir = {}
            )
        }
    }
}
