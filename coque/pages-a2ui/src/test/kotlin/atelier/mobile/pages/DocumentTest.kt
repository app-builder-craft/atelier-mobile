package atelier.mobile.pages

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DocumentTest {
    private val create = """
        {"version":"v0.9","createSurface":{"surfaceId":"essai","catalogId":"$CATALOGUE"}}
    """.trimIndent()
    private val model = """
        {"version":"v0.9","updateDataModel":{"surfaceId":"essai","path":"/",
          "value":{"contact":{"nom":"","accord":false},"explicite":null}}}
    """.trimIndent()
    private val root = """
        {"id":"root","component":"Column","children":["nom","accord","bouton","lien"]}
    """.trimIndent()
    private val nom = """
        {"id":"nom","component":"TextField","label":"Nom","value":{"path":"/contact/nom"}}
    """.trimIndent()
    private val accord = """
        {"id":"accord","component":"CheckBox","label":"Accord","value":{"path":"/contact/accord"}}
    """.trimIndent()
    private val bouton = """
        {"id":"bouton","component":"Button","child":"titre",
         "action":{"event":{"name":"catalogue.inedit","context":{"nom":{"path":"/contact/nom"}}}}}
    """.trimIndent()
    private val lien = """
        {"id":"lien","component":"Button","child":"suite",
         "action":{"functionCall":{"call":"openUrl","args":{"url":"/atelier/vitrine"}}}}
    """.trimIndent()
    private val titre = """{"id":"titre","component":"Text","text":"Valider"}"""
    private val suite = """{"id":"suite","component":"Text","text":"Vitrine"}"""
    private val honnete = document(root, nom, accord, bouton, lien, titre, suite, modele = model)

    private fun document(vararg composants: String, modele: String? = null): String {
        val rendu = """{"version":"v0.9","updateComponents":{"surfaceId":"essai","components":[${composants.joinToString(
            ","
        )}]}}"""
        return listOfNotNull(create, modele, rendu).joinToString(",", "[", "]")
    }

    private fun accepter(source: String) = lireDocument(source.encodeToByteArray())

    private fun refuser(source: String) {
        assertThrows(Exception::class.java) { accepter(source) }
    }

    @Test
    fun memesDocumentsQueLaPublication() {
        val corpus = requireNotNull(javaClass.getResourceAsStream("/catalogue-cas.json"))
            .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        for (cas in corpus.getValue("pages").jsonArray) {
            val exemple = cas.jsonObject
            val messages = exemple.getValue("messages").toString()
            val resultat = runCatching { accepter(messages) }
            assertEquals(
                exemple.getValue("nom").jsonPrimitive.content,
                exemple.getValue("accepte").jsonPrimitive.boolean,
                resultat.isSuccess
            )
        }
    }

    @Test
    fun formulaireEtGesteInconnu() {
        val page = accepter(honnete)
        assertEquals(Champ.Texte, page.champs["/contact/nom"])
        assertEquals(Champ.Booleen, page.champs["/contact/accord"])
        assertEquals(
            Geste("catalogue.inedit", mapOf("nom" to "/contact/nom")),
            page.gestes["bouton"]
        )
        assertEquals(setOf("/atelier/vitrine"), page.destinations)
        assertEquals(3, page.messages.size)
    }

    @Test
    fun versionEtCatalogue() {
        accepter(honnete.replace("v0.9", "v0.9.1"))
        refuser(honnete.replace("v0.9", "v1.0"))
        refuser(honnete.replace(CATALOGUE, "https://lanterne.invalid/catalogue"))
    }

    @Test
    fun surfaceUniqueEtModeleNonSynchronise() {
        refuser(honnete.replaceFirst("essai", "autre"))
        refuser(
            honnete.replace(
                "\"updateComponents\":{\"surfaceId\":\"essai\"",
                "\"updateComponents\":{\"surfaceId\":\"autre\""
            )
        )
        refuser(honnete.replaceFirst("\"catalogId\"", "\"shouldSendDataModel\":true,\"catalogId\""))
        refuser(honnete.replaceFirst("\"catalogId\"", "\"theme\":{},\"catalogId\""))
        refuser(honnete.replaceFirst(create, "$create,$create"))
    }

    @Test
    fun clesSansAmbiguite() {
        refuser(
            honnete.replace("\"text\":\"Valider\"", "\"text\":\"Valider\",\"te\\u0078t\":\"piège\"")
        )
    }

    @Test
    fun textesBornes() {
        accepter(honnete.replace("Valider", "a".repeat(MAX_TEXTE)))
        refuser(honnete.replace("Valider", "a".repeat(MAX_TEXTE + 1)))
    }

    @Test
    fun largeurBornee() {
        fun page(taille: Int): String {
            val enfants = (1 until taille).map { "t$it" }
            val colonne = """{"id":"root","component":"Column","children":[${enfants.joinToString {
                "\"$it\""
            }}]}"""
            val textes = enfants.map { """{"id":"$it","component":"Text","text":"A"}""" }
            return document(colonne, *textes.toTypedArray())
        }
        accepter(page(MAX_COMPOSANTS))
        refuser(page(MAX_COMPOSANTS + 1))
    }

    @Test
    fun profondeurDuGraphe() {
        fun chaine(taille: Int): String {
            val noeuds = List(taille) {
                val id = if (it == 0) "root" else "c$it"
                if (it + 1 < taille) {
                    """{"id":"$id","component":"Card","child":"c${it + 1}"}"""
                } else {
                    """{"id":"$id","component":"Text","text":"A"}"""
                }
            }
            return document(*noeuds.toTypedArray())
        }
        accepter(chaine(MAX_PROFONDEUR))
        refuser(chaine(MAX_PROFONDEUR + 1))
    }

    @Test
    fun profondeurJsonAvantParseur() {
        val contenu = "[".repeat(MAX_JSON) + "0" + "]".repeat(MAX_JSON)
        val horsProfil = honnete.replace("\"text\":\"Valider\"", "\"text\":$contenu")
        val rejet = assertThrows(IllegalArgumentException::class.java) { accepter(horsProfil) }
        assertEquals("Failed requirement.", rejet.message)
    }

    @Test
    fun pasDeCycleNiDeMultiplication() {
        refuser(document("""{"id":"root","component":"Card","child":"root"}"""))
        val colonne = """{"id":"root","component":"Column","children":["titre","titre"]}"""
        refuser(document(colonne, titre))
        refuser(honnete.replace("\"nom\",\"accord\"", "\"absent\",\"accord\""))
        refuser(honnete.replaceFirst("\"id\":\"nom\"", "\"id\":\"titre\""))
    }

    @Test
    fun pasDeGabarits() {
        val gabarit = """
            {"id":"root","component":"Column","children":{"componentId":"titre","path":"/choix"}}
        """.trimIndent()
        refuser(document(gabarit, titre))
    }

    @Test
    fun listeEnRacine() {
        val liste = """{"id":"root","component":"List","children":["titre"]}"""
        assertEquals(true, accepter(document(liste, titre)).listeEnRacine)
        val cadre = """{"id":"root","component":"Card","child":"liste"}"""
        refuser(document(cadre, liste.replace("root", "liste"), titre))
    }

    @Test
    fun aucuneRessourceNiEffetAutomatique() {
        for (type in listOf("Image", "Video", "AudioPlayer", "Modal")) {
            refuser(
                document("""{"id":"root","component":"$type","url":"https://lanterne.invalid/a"}""")
            )
        }
        refuser(honnete.replaceFirst("\"text\":\"Valider\"", "\"text\":\"Valider\",\"onLoad\":{}"))
        refuser(honnete.replace("openUrl", "callAgentFunction"))
        refuser(
            honnete.replace(
                "Valider",
                "A"
            ).replace(
                "\"text\":\"A\"",
                "\"text\":{\"call\":\"openUrl\",\"args\":{\"url\":\"/contact\"}}"
            )
        )
    }

    @Test
    fun navigationRelativeEtCanonique() {
        for (url in listOf(
            "https://lanterne.invalid",
            "//lanterne",
            "/../lanterne",
            "/a?b",
            "/a%2fb",
            "/a#b",
            "/a//b"
        )) {
            refuser(honnete.replace("/atelier/vitrine", url))
        }
        refuser(
            honnete.replace("\"url\":\"/atelier/vitrine\"", "\"url\":{\"path\":\"/contact/nom\"}")
        )
    }

    @Test
    fun calculEtLiaisonsBornes() {
        refuser(
            honnete.replace(
                "\"label\":\"Nom\"",
                "\"label\":\"Nom\",\"validationRegexp\":\"(a+)+$\""
            )
        )
        refuser(
            honnete.replace(
                "\"label\":\"Nom\"",
                "\"label\":\"Nom\",\"checks\":[{\"condition\":{\"call\":\"regex\"}}]"
            )
        )
        refuser(honnete.replace("/contact/nom", "/contact"))
        refuser(honnete.replace("/contact/nom", "contact/nom"))
        refuser(honnete.replace("\"label\":\"Nom\"", "\"variant\":\"obscured\",\"label\":\"Nom\""))
    }
}
