package atelier.mobile.interfaceui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class PolitiquesAndroidTest {
    @Test
    fun manifesteFusionneControleLeReseauEtLesPermissions() {
        val manifeste = manifesteFusionne()
        val application = manifeste.enfants().single { it.tagName == "application" }
        assertEquals(
            "Politique réseau obligatoire.",
            "@xml/securite_reseau",
            application.android("networkSecurityConfig")
        )
        val identifiant = manifeste.getAttribute("package")
        val permissionsAutorisees = setOf(
            "$identifiant.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        )
        val permissionsInterdites = manifeste.enfants()
            .filter { it.tagName.startsWith("uses-permission") }
            .map { it.android("name") } - permissionsAutorisees
        assertTrue(
            "Permissions interdites dans la coque : $permissionsInterdites",
            permissionsInterdites.isEmpty()
        )
    }

    @Test
    fun configurationReseauInterditLeTraficEnClair() {
        for (fichier in ressources("securite_reseau")) {
            val reseau = racine(fichier)
            val regles = reseau.getElementsByTagName("*")
            val base = reseau.enfants().filter { it.tagName == "base-config" }
            assertEquals(
                "Une configuration réseau de base obligatoire dans $fichier.",
                1,
                base.size
            )
            assertEquals(
                "Trafic en clair interdit dans $fichier.",
                "false",
                base.single().getAttribute("cleartextTrafficPermitted")
            )
            for (i in 0 until regles.length) {
                val regle = regles.item(i) as Element
                if (regle.hasAttribute("cleartextTrafficPermitted")) {
                    assertEquals(
                        "Trafic en clair interdit dans $fichier.",
                        "false",
                        regle.getAttribute("cleartextTrafficPermitted")
                    )
                }
            }
        }
    }

    @Test
    fun sauvegardesEtTransfertsExcluentLesDonnees() {
        val manifeste = manifesteFusionne()
        val application = manifeste.enfants().single { it.tagName == "application" }
        assertEquals(
            "Sauvegarde automatique interdite.",
            "false",
            application.android("allowBackup")
        )
        assertEquals(
            "Sauvegarde Android 11 et antérieur interdite.",
            "false",
            application.android("fullBackupContent")
        )
        assertEquals(
            "Exclusions de transfert obligatoires.",
            "@xml/exclusions_sauvegarde",
            application.android("dataExtractionRules")
        )
        val domaines = setOf(
            "root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref"
        )
        for (fichier in ressources("exclusions_sauvegarde")) {
            val regles = racine(fichier)
            for (mode in listOf("cloud-backup", "device-transfer")) {
                val exclusions = regles.enfants().single { it.tagName == mode }.enfants()
                val exclus = exclusions.filter {
                    it.tagName == "exclude" &&
                        it.getAttribute("path") == "."
                }
                    .map { it.getAttribute("domain") }.toSet()
                assertEquals(
                    "Exclure toutes les données pour $mode dans $fichier.",
                    domaines,
                    exclus
                )
            }
        }
    }

    private fun ressources(nom: String): List<File> {
        assertTrue("Ressource obligatoire : $nom.", File("src/main/res/xml/$nom.xml").isFile)
        return File("src").walkTopDown().filter {
            val dossier = it.parentFile
            it.name == "$nom.xml" && dossier?.name?.startsWith("xml") == true &&
                dossier.parentFile?.name == "res"
        }.toList()
    }

    private fun manifesteFusionne(): Element =
        racine(File(requireNotNull(System.getProperty("manifeste"))))

    private fun racine(fichier: File): Element = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder().parse(fichier).documentElement

    private fun Element.android(nom: String): String =
        getAttributeNS("http://schemas.android.com/apk/res/android", nom)

    private fun Element.enfants(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
}
