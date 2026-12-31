package atelier.mobile.interfaceui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import atelier.mobile.android.enregistrerFichier
import atelier.mobile.android.incidentTemoin
import atelier.mobile.android.lireFichier
import atelier.mobile.android.obtenirService
import atelier.mobile.android.politiqueTemoin
import atelier.mobile.moteur.Droit
import atelier.mobile.moteur.Entree
import atelier.mobile.moteur.Fichier
import atelier.mobile.moteur.Ordre
import atelier.mobile.moteur.ResultatAppel
import atelier.mobile.moteur.Service
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// Android peut recréer l’écran à tout moment, par exemple pour appliquer un thème après le
// démarrage. Le travail appartient donc au processus : sa réponse arrive sur l’écran courant.
private val travail = CoroutineScope(Dispatchers.Main)
private lateinit var ecran: ActiviteRaccord
private var fichier: Fichier? = null

class ActiviteRaccord : ComponentActivity() {
    private lateinit var texte: TextView

    private val choisir = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        travail.launch {
            val piece = uri?.let { lireFichier(it) }
            afficher(if (piece == null) "photo:aucune" else "photo:${obtenirService().deposer(piece).etat()}")
        }
    }

    private val ranger = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        travail.launch {
            val recu = fichier
            afficher("rangement:${uri != null && recu != null && enregistrerFichier(uri, recu)}")
            fichier = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        texte = TextView(this)
        setContentView(texte)
        ecran = this
        travail.launch {
            val service = obtenirService()
            check(obtenirService() === service)
            afficher("pret:${service.profil()}")
            traiter(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        traiter(intent)
    }

    private fun traiter(intent: Intent) {
        val action = intent.getStringExtra("essai") ?: return
        travail.launch {
            val service = obtenirService()
            val message = when (action) {
                "profil" -> service.profil()
                "politique" -> politiqueTemoin(intent.getStringExtra("port")!!.toInt())
                "connexion" -> service.entrer(Entree("Mina", "secret-invente")).etat() + ":" + service.profil()
                "lire" -> when (val retour = service.parcourir()) {
                    is ResultatAppel.Succes -> "lignes=${retour.valeur.navires.size}"
                    else -> retour.etat()
                }
                "accepte", "refuse", "interdit", "tardif", "interrompu" ->
                    service.modifier(Ordre(action)).etat()

                "sortie" -> service.sortir().etat() + ":" + service.profil()
                "photo" -> {
                    ecran.choisir.launch(arrayOf("image/*"))
                    "choix"
                }
                "telecharger" -> when (val retour = service.telecharger()) {
                    is ResultatAppel.Succes -> {
                        val recu = retour.valeur
                        fichier = recu
                        ecran.ranger.launch(recu.nom ?: "edition.bin")
                        "choix"
                    }
                    else -> retour.etat()
                }
                "illisible", "cle-perdue" -> {
                    incidentTemoin(action)
                    "effectue"
                }
                else -> error(action)
            }
            afficher("$action:$message")
        }
    }

    private fun Service.profil(): String {
        val session = session.value ?: return "connexion"
        val menu = session.menu.joinToString(",") { it.chemin }
        return "${session.personne.identifiant}:$menu:${peut(Droit.PORT_MODIFIER)}"
    }

    private fun afficher(message: String) {
        ecran.texte.text = message
        Log.i("M3bTemoin", message)
    }

    private fun ResultatAppel<*, *>.etat() = when (this) {
        is ResultatAppel.Succes -> "succes"
        is ResultatAppel.Refus -> "refus-$statut"
        is ResultatAppel.HorsContrat -> "hors-contrat-$statut"
        ResultatAppel.DroitManquant -> "droit-manquant"
        ResultatAppel.SessionFermee -> "session-fermee"
        ResultatAppel.RequeteInvalide -> "requete-invalide"
        ResultatAppel.Injoignable -> "injoignable"
    }
}
