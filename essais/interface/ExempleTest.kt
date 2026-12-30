package atelier.mobile.interfaceui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import atelier.exemple.Ecriture
import atelier.exemple.Exemple
import atelier.exemple.Ligne
import atelier.exemple.Page
import atelier.mobile.moteur.Droit
import atelier.mobile.moteur.Identifiants
import atelier.mobile.moteur.ResultatAppel
import atelier.mobile.moteur.SaisieInstrument
import atelier.mobile.moteur.Service
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExempleTest {
    @Test
    fun chargementVideCoupurePagesEtReponseRemplacee() = verifier { service, garder ->
        val ancienne = CompletableDeferred<Page>()
        val vm = garder(
            Exemple(
                SavedStateHandle(),
                service.session,
                lirePage = { nom, page ->
                    when {
                        nom == "ancien" -> withContext(NonCancellable) {
                            ResultatAppel.Succes(ancienne.await())
                        }

                        nom == "coupure" -> ResultatAppel.Injoignable

                        nom.isEmpty() -> ResultatAppel.Succes(Page(emptyList(), null))

                        page == 1 -> ResultatAppel.Succes(Page(listOf(Ligne("1", nom)), 2))

                        else -> ResultatAppel.Succes(Page(listOf(Ligne("2", nom)), null))
                    }
                },
                envoyer = { error("Écriture inattendue") },
                relireFiche = { error("Relecture inattendue") },
                peutEcrire = { false }
            )
        )
        assertTrue(vm.etat.value.lecture.attente)
        runCurrent()
        assertTrue(vm.etat.value.lecture.lue)
        assertTrue(vm.etat.value.lecture.lignes.isEmpty())

        vm.chercher("coupure")
        runCurrent()
        assertEquals(ResultatAppel.Injoignable, vm.etat.value.lecture.echec)
        vm.chercher("ancien")
        runCurrent()
        vm.chercher("récent")
        runCurrent()
        ancienne.complete(Page(listOf(Ligne("0", "ancien")), null))
        runCurrent()
        assertEquals(listOf(Ligne("1", "récent")), vm.etat.value.lecture.lignes)
        vm.pageSuivante()
        assertEquals(1, vm.etat.value.lecture.lignes.size)
        runCurrent()
        assertEquals(listOf("1", "2"), vm.etat.value.lecture.lignes.map(Ligne::id))
        assertEquals(null, vm.etat.value.lecture.suivante)

        service.fermerSession()
        runCurrent()
        assertFalse(vm.etat.value.sessionOuverte)
        assertTrue(vm.etat.value.lecture.lignes.isEmpty())
    }

    @Test
    fun refusPuisDoubleAppuiSuccesEtRelecture() = verifier { service, garder ->
        val appels = mutableListOf<String>()
        val refusDuMoteur = service.creer(SaisieInstrument(nom = "", famille = "Cordes"))
        val succesDuMoteur = service.creer(SaisieInstrument(nom = "Luth", famille = "Cordes"))
        val vm = garder(
            Exemple(
                SavedStateHandle(),
                service.session,
                lirePage = { _, _ -> ResultatAppel.Succes(Page(emptyList(), null)) },
                envoyer = { nom ->
                    appels += nom
                    when (val retour = if (nom.isEmpty()) refusDuMoteur else succesDuMoteur) {
                        is ResultatAppel.Succes -> ResultatAppel.Succes(
                            Ligne(retour.valeur.id, retour.valeur.nom)
                        )

                        is ResultatAppel.Refus -> retour

                        else -> error("Résultat inattendu : $retour")
                    }
                },
                relireFiche = { id ->
                    appels += id
                    ResultatAppel.Succes(Ligne(id, "Valeur relue"))
                },
                peutEcrire = { service.peut(Droit.CATALOGUE_CREER) }
            )
        )
        vm.enregistrer("")
        runCurrent()
        val refus = vm.etat.value.ecriture as Ecriture.Refusee
        val champ = (refus.resultat as ResultatAppel.Refus).champs.single()
        assertEquals("nom", champ.champ)

        vm.enregistrer("Luth")
        vm.enregistrer("Luth")
        assertEquals(Ecriture.EnCours, vm.etat.value.ecriture)
        runCurrent()
        assertEquals(listOf("", "Luth", "i010"), appels)
        val confirme = vm.etat.value.ecriture as Ecriture.Confirmee
        assertEquals("Valeur relue", (confirme.relecture as ResultatAppel.Succes).valeur.libelle)
    }

    @Test
    fun coupureApresEnvoiEtRepriseSansRejouer() = verifier { service, garder ->
        var envois = 0
        var autorise = false
        fun vm(reprise: SavedStateHandle) = garder(
            Exemple(
                reprise,
                service.session,
                lirePage = { _, _ -> ResultatAppel.Succes(Page(emptyList(), null)) },
                envoyer = {
                    envois++
                    ResultatAppel.Injoignable
                },
                relireFiche = { error("Relecture inattendue") },
                peutEcrire = { autorise }
            )
        )
        val initial = vm(SavedStateHandle())
        initial.enregistrer("Luth")
        runCurrent()
        assertEquals(0, envois)
        autorise = true
        initial.enregistrer("Luth")
        runCurrent()
        assertEquals(Ecriture.Incertaine, initial.etat.value.ecriture)
        val repris = vm(SavedStateHandle(mapOf("aVerifier" to true, "requete" to "Luth")))
        repris.enregistrer("Luth")
        runCurrent()
        assertEquals("Luth", repris.etat.value.requete)
        assertEquals(Ecriture.Incertaine, repris.etat.value.ecriture)
        assertEquals(1, envois)
    }

    private fun verifier(essai: suspend TestScope.(Service, (Exemple) -> Exemple) -> Unit) =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            val stockage = ViewModelStore()
            var modele = 0
            var envoi = 0
            val transport = MockEngine {
                when (it.url.encodedPath.substringAfterLast('/')) {
                    "connexion" -> respond(
                        """{"jeton":"jeton-essai","personne":{"nom":"Essai"},"chemins":["/catalogue"],
                       "menu":[{"titre":"Catalogue","chemin":"/catalogue","actions":["creer"],"enfants":[]}]}""",
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )

                    "instruments" -> if (envoi++ == 0) {
                        respond(
                            """{"type":"champ-invalide","errors":[{"field":"nom","message":"Valeur refusée."}]}""",
                            HttpStatusCode.UnprocessableEntity,
                            headersOf(HttpHeaders.ContentType, "application/problem+json")
                        )
                    } else {
                        respond(
                            """{"id":"i010","nom":"Luth","famille":"Cordes"}""",
                            HttpStatusCode.Created,
                            headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    }

                    else -> error("Appel inattendu : ${it.url}")
                }
            }
            val service = Service.raccorder(transport, emptyMap(), null)
            try {
                assertTrue(service.entrer(Identifiants("essai", "essai")) is ResultatAppel.Succes)
                essai(service) { it.also { vm -> stockage.put("essai${modele++}", vm) } }
            } finally {
                stockage.clear()
                transport.close()
                Dispatchers.resetMain()
            }
        }
}
