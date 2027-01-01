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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import atelier.mobile.android.obtenirService
import atelier.mobile.moteur.Identifiants
import atelier.mobile.moteur.Menu
import atelier.mobile.moteur.Service
import atelier.mobile.pages.EtatPage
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
                                etat = { Etat(it) },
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

@Composable
private fun Etat(etat: EtatPage) {
    val texte =
        when (etat) {
            is EtatPage.Chargement -> {
                if (etat.pageVisible) "Mise à jour…" else "La page arrive…"
            }

            EtatPage.Affichee -> {
                return
            }

            is EtatPage.HorsLigne -> {
                if (etat.pageVisible) {
                    "Pas de connexion. Ta saisie est gardée."
                } else {
                    "Pas de connexion. La page ne peut pas encore s’ouvrir."
                }
            }

            EtatPage.Envoi -> {
                "Envoi en cours…"
            }

            is EtatPage.NonEnvoye -> {
                "Pas de connexion. Rien n’a été envoyé."
            }

            EtatPage.SansReponse -> {
                "Aucune réponse à ton envoi. Vérifie le résultat avant de réessayer."
            }

            is EtatPage.Refus -> {
                if (etat.auChamp) return
                etat.message ?: "Le service a refusé la demande."
            }

            is EtatPage.Indisponible -> {
                etat.message ?: "Cette page est indisponible."
            }
        }
    Text(
        texte,
        Modifier.semantics {
            when (etat) {
                is EtatPage.NonEnvoye -> {
                    // Deux titres distincts et le même texte pour la synthèse.
                    paneTitle = if (etat.tentative % 2 == 0) texte else "$texte\u200B"
                }

                EtatPage.SansReponse, is EtatPage.Refus,
                is EtatPage.Indisponible -> paneTitle = texte

                else -> liveRegion = LiveRegionMode.Polite
            }
        }
    )
}
