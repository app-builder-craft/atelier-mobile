package atelier.fabrication

import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

abstract class VerifierAutorisations : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifeste: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val declaration: ConfigurableFileCollection

    @get:Input
    abstract val avecContrats: Property<Boolean>

    @TaskAction
    fun verifier() {
        val xml = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder().parse(manifeste.get().asFile).documentElement
        val enfants = xml.childNodes
        val permissions = (0 until enfants.length).mapNotNull { enfants.item(it) as? Element }
            .filter { it.tagName.startsWith("uses-permission") }
            .map { it.getAttributeNS("http://schemas.android.com/apk/res/android", "name") }
            .toSortedSet()
        val internes = buildSet {
            add("${xml.getAttribute("package")}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
            if (avecContrats.get()) {
                add("android.permission.INTERNET")
                add("android.permission.ACCESS_NETWORK_STATE")
            }
        }
        val declarees = mutableSetOf<String>()
        declaration.singleFile.takeIf {
            it.exists()
        }?.readLines()?.forEachIndexed { indice, brute ->
            val ligne = brute.trim()
            if (ligne.isNotEmpty() && !ligne.startsWith('#')) {
                val nom = ligne.substringBefore('=').trim()
                val emplacement = "interface/autorisations.txt:${indice + 1}"
                require(
                    nom.isNotEmpty() && nom.none(Char::isWhitespace) &&
                        ligne.substringAfter('=', "").isNotBlank()
                ) {
                    "$emplacement : indiquez NOM = raison pour $nom."
                }
                require(declarees.add(nom)) {
                    "$emplacement : autorisation déclarée deux fois : $nom."
                }
            }
        }
        val inconnues = permissions - internes - declarees
        require(inconnues.isEmpty()) {
            "Autorisations du manifeste fusionné sans raison dans interface/autorisations.txt : " +
                inconnues.joinToString()
        }
        val manquantes = internes - permissions
        require(manquantes.isEmpty()) {
            "Autorisations nécessaires au fonctionnement de l’atelier absentes : " +
                manquantes.joinToString()
        }
    }
}
