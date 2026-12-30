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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ActivitePrincipale : ComponentActivity() {
    private val ecran = CoroutineScope(Dispatchers.Main)
    private lateinit var texte: TextView
    private lateinit var service: Service
    private var fichier: Fichier? = null

    private val choisir = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        ecran.launch {
            val piece = uri?.let { lireFichier(it) }
            afficher(if (piece == null) "photo:aucune" else "photo:${service.deposer(piece).etat()}")
        }
    }

    private val ranger = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        ecran.launch {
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
        ecran.launch {
            service = obtenirService()
            check(obtenirService() === service)
            afficher("pret:${profil()}")
            traiter(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        traiter(intent)
    }

    override fun onDestroy() {
        ecran.cancel()
        super.onDestroy()
    }

    private fun traiter(intent: Intent) {
        val action = intent.getStringExtra("essai") ?: return
        ecran.launch {
            val message = when (action) {
                "profil" -> profil()
                "politique" -> politiqueTemoin(intent.getStringExtra("port")!!.toInt())
                "connexion" -> service.entrer(Entree("Mina", "secret-invente")).etat() + ":" + profil()
                "lire" -> when (val retour = service.parcourir()) {
                    is ResultatAppel.Succes -> "lignes=${retour.valeur.navires.size}"
                    else -> retour.etat()
                }
                "accepte", "refuse", "interdit", "tardif", "interrompu" ->
                    service.modifier(Ordre(action)).etat()

                "sortie" -> service.sortir().etat() + ":" + profil()
                "photo" -> {
                    choisir.launch(arrayOf("image/*"))
                    "choix"
                }
                "telecharger" -> when (val retour = service.telecharger()) {
                    is ResultatAppel.Succes -> {
                        val recu = retour.valeur
                        fichier = recu
                        ranger.launch(recu.nom ?: "edition.bin")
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

    private fun profil(): String {
        val session = service.session.value ?: return "connexion"
        val menu = session.menu.joinToString(",") { it.chemin }
        return "${session.personne.identifiant}:$menu:${service.peut(Droit.PORT_MODIFIER)}"
    }

    private fun afficher(message: String) {
        texte.text = message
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
