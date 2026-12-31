package atelier.mobile.interfaceui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import atelier.mobile.android.obtenirService
import atelier.mobile.moteur.Identifiants
import atelier.mobile.moteur.Menu
import atelier.mobile.moteur.Service
import atelier.mobile.pages.PageDecrite
import kotlinx.coroutines.launch

class ActivitePrincipale : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setContent {
            val service by produceState<Service?>(null) { value = obtenirService() }
            IdentiteProvisoire {
                service?.let { Navigation(it) }
            }
        }
    }
}

@Composable
private fun Navigation(service: Service) {
    val session by service.session.collectAsState()
    var pile by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val destination = pile.lastOrNull()
    val scope = rememberCoroutineScope()
    fun ouvrir(chemin: String) {
        if (service.permetPage(chemin)) pile = ArrayList(pile + chemin)
    }
    fun retour() {
        pile = ArrayList(pile.dropLast(1))
    }
    BackHandler(destination != null) { retour() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            val menu = session?.menu
            when {
                menu == null -> Button(onClick = {
                    scope.launch { service.entrer(Identifiants("Mina", "fictif")) }
                }) { Text("Entrer") }

                else -> {
                    Button(onClick = {
                        pile = arrayListOf()
                        scope.launch { service.sortir() }
                    }) { Text("Quitter") }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        when (destination) {
                            null -> MenuLanterne(menu, ::ouvrir)
                            "/catalogue" -> Text("Ecran natif")
                            else -> service.PageDecrite(
                                destination,
                                indisponible = { pile = arrayListOf() },
                                ouvrir = ::ouvrir
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuLanterne(menu: List<Menu>, ouvrir: (String) -> Unit) {
    for (entree in menu) {
        if (entree.chemin.isNotEmpty()) {
            Button(onClick = { ouvrir(entree.chemin) }) { Text(entree.titre) }
        }
        MenuLanterne(entree.enfants, ouvrir)
    }
}
