package atelier.mobile.interfaceui

import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.core.locationbutton.compose.LocationButton
import androidx.core.locationbutton.compose.LocationButtonTextType
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import atelier.mobile.android.lireFichier
import atelier.mobile.android.obtenirService
import atelier.mobile.moteur.Droit
import atelier.mobile.moteur.Entree
import atelier.mobile.moteur.ResultatAppel
import atelier.mobile.moteur.Service
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class PhotoTemoin : FileProvider()

class ActivitePrincipale : ComponentActivity() {
    private val etat = mutableIntStateOf(R.string.accueil)
    private val dossier get() = File(cacheDir, "prise")
    private val photo get() = dossier.resolve("preuve.jpg")
    private val reglage get() = getSharedPreferences("reglage", MODE_PRIVATE)
    private lateinit var service: Service
    private var envoi: Job? = null
    private var recherche: CancellationTokenSource? = null

    // Le lanceur appartient à ComponentActivity.
    @SuppressLint("InvalidFragmentVersionForActivityResult")
    private val notification =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) notifier() else afficher(R.string.notification_refusee)
        }

    // Le lanceur appartient à ComponentActivity.
    @SuppressLint("InvalidFragmentVersionForActivityResult")
    private val appareil =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { prise ->
            envoi =
                lifecycleScope.launch {
                    try {
                        val piece = if (prise && autorise()) lireFichier(uriPhoto()) else null
                        val resultat = piece?.let { service.deposer(it) }
                        afficher(
                            when (resultat) {
                                null -> R.string.photo_annulee
                                is ResultatAppel.Succes -> R.string.photo_envoyee
                                else -> R.string.photo_refusee
                            }
                        )
                    } finally {
                        photo.delete()
                    }
                }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 36.dp)) {
                    Bouton(R.string.connexion) {
                        agir { service.entrer(Entree("Mina", "secret-invente")) }
                    }
                    Bouton(R.string.regler) { agir { if (autorise()) memoriser() } }
                    Bouton(R.string.relire) { agir { service.actualiserSession() } }
                    Bouton(R.string.sortie) { agir { service.sortir() } }
                    Bouton(R.string.photo) { if (autorise()) photographier() }
                    LocationButton(
                        modifier = Modifier.width(270.dp).height(56.dp),
                        textType = LocationButtonTextType.UsePreciseLocation,
                        onPermissionResult = {
                            if (it) position() else afficher(R.string.position_refusee)
                        }
                    )
                    Bouton(R.string.notifier) { demanderNotification() }
                    Text(stringResource(etat.intValue))
                }
            }
        }
        lifecycleScope.launch {
            service = obtenirService()
            combine(service.session, service.etape) { _, _ -> autorise() }.collect { autorisee ->
                if (autorisee) {
                    afficher(R.string.droit_accorde)
                } else {
                    envoi?.cancel()
                    photo.delete()
                    check(deleteSharedPreferences("reglage") || !reglage.contains("choix"))
                    afficher(R.string.droit_absent)
                }
            }
        }
    }

    @Composable
    private fun Bouton(texte: Int, action: () -> Unit) {
        Button(onClick = action) { Text(stringResource(texte)) }
    }

    private fun autorise() = ::service.isInitialized && service.peut(Droit.PORT_MODIFIER)

    private fun agir(action: suspend () -> Unit) {
        if (::service.isInitialized) lifecycleScope.launch { action() }
    }

    @SuppressLint("UseKtx") // Le message de réussite dépend du résultat de commit().
    private fun memoriser() {
        val valeur = "preference-fictive-Mina"
        check(reglage.edit().putString("choix", valeur).commit())
        check(reglage.getString("choix", null) == valeur)
        afficher(R.string.reglage_garde)
    }

    private fun uriPhoto() = FileProvider.getUriForFile(this, "$packageName.photo", photo)

    private fun photographier() {
        dossier.mkdirs()
        photo.delete()
        try {
            appareil.launch(uriPhoto())
        } catch (_: ActivityNotFoundException) {
            afficher(R.string.photo_annulee)
        }
    }

    private fun position() {
        if (checkSelfPermission(ACCESS_FINE_LOCATION) != PERMISSION_GRANTED) {
            afficher(R.string.position_refusee)
            return
        }
        recherche?.cancel()
        val rechercheCourante = CancellationTokenSource()
        recherche = rechercheCourante
        val demande =
            CurrentLocationRequest
                .Builder()
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setMaxUpdateAgeMillis(0)
                .setDurationMillis(20_000)
                .build()
        try {
            LocationServices
                .getFusedLocationProviderClient(this)
                .getCurrentLocation(demande, rechercheCourante.token)
                .addOnSuccessListener(this) { lieu ->
                    if (lieu != null &&
                        checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED
                    ) {
                        // L’AVD fournit les seules coordonnées lues. Aucune position sur disque.
                        if (lieu.latitude in 47.9..48.1 && lieu.longitude in 1.9..2.1) {
                            afficher(R.string.position_lue)
                        } else {
                            afficher(R.string.position_indisponible)
                        }
                    } else {
                        afficher(R.string.position_indisponible)
                    }
                }.addOnFailureListener(this) { afficher(R.string.position_indisponible) }
        } catch (_: SecurityException) {
            afficher(R.string.position_refusee)
        }
    }

    private fun demanderNotification() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(POST_NOTIFICATIONS) != PERMISSION_GRANTED
        ) {
            notification.launch(POST_NOTIFICATIONS)
        } else {
            notifier()
        }
    }

    private fun notifier() {
        val gestionnaire = getSystemService(NotificationManager::class.java)
        if ((
                Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(POST_NOTIFICATIONS) != PERMISSION_GRANTED
                ) ||
            !gestionnaire.areNotificationsEnabled()
        ) {
            afficher(R.string.notification_refusee)
            return
        }
        gestionnaire.createNotificationChannel(
            NotificationChannel(
                "preuve",
                getString(R.string.notifier),
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
        val avis =
            NotificationCompat
                .Builder(this, "preuve")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.notification_titre))
                .build()
        gestionnaire.notify(1, avis)
        afficher(R.string.notification_publiee)
    }

    private fun afficher(message: Int) {
        etat.intValue = message
        Log.i("M3bTemoin", getString(message))
    }
}
