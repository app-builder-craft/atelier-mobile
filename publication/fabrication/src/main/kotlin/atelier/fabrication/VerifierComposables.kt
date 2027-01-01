package atelier.fabrication

import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.w3c.dom.Element

private fun Element.elements(nom: String) = getElementsByTagName(nom).let { liste ->
    List(liste.length) { liste.item(it) as Element }
}

private class ComposableCompile(val nom: String, val signature: String) :
    MethodVisitor(Opcodes.ASM9) {
    private var composable = false
    private var apercu = false
    private var finComposer: Label? = null
    private val finsInline = mutableSetOf<Label>()
    var ligne = 0
        private set
    val aEssayer get() = composable && !apercu && finComposer !in finsInline

    override fun visitAnnotation(type: String, visible: Boolean): AnnotationVisitor? {
        when (type) {
            "Landroidx/compose/runtime/Composable;" -> composable = true

            "Landroidx/compose/ui/tooling/preview/Preview;",
            "Landroidx/compose/ui/tooling/preview/Preview\$Container;" -> apercu = true
        }
        return null
    }

    override fun visitLineNumber(numero: Int, debut: Label) {
        if (ligne == 0) ligne = numero
    }

    override fun visitLocalVariable(
        variable: String,
        type: String,
        generique: String?,
        debut: Label,
        fin: Label,
        index: Int
    ) {
        if (variable == "\$composer") finComposer = fin
        if (variable == "\$i\$f\$${nom.substringBefore('-')}") finsInline += fin
    }
}

private class ComposablesCompiles : ClassVisitor(Opcodes.ASM9) {
    var source: String? = null
        private set
    val methodes = mutableListOf<ComposableCompile>()
    private var synthetique = false

    override fun visitAnnotation(type: String, visible: Boolean): AnnotationVisitor? {
        if (type != "Lkotlin/Metadata;") return null
        return object : AnnotationVisitor(Opcodes.ASM9) {
            override fun visit(nom: String?, valeur: Any?) {
                // Kotlin réserve le type de métadonnées 3 aux classes synthétiques.
                if (nom == "k" && valeur == 3) synthetique = true
            }
        }
    }

    override fun visitSource(nom: String, debug: String?) {
        source = nom
    }

    override fun visitMethod(
        acces: Int,
        nom: String,
        signature: String,
        generique: String?,
        exceptions: Array<out String>?
    ): MethodVisitor? {
        val masques = Opcodes.ACC_SYNTHETIC or Opcodes.ACC_BRIDGE or Opcodes.ACC_ABSTRACT
        if (synthetique || acces and masques != 0 || "\$lambda\$" in nom) return null
        val compose = Type.getArgumentTypes(signature).any {
            it.descriptor == "Landroidx/compose/runtime/Composer;"
        }
        return if (compose) ComposableCompile(nom, signature).also(methodes::add) else null
    }
}

abstract class VerifierComposables : DefaultTask() {
    @get:Classpath
    abstract val archive: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val rapport: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val racine: DirectoryProperty

    @TaskAction
    fun verifier() {
        val paquet = Regex("""(?m)^\s*package\s+([\w.]+)""")
        val fichiers = sources.files.associateBy {
            val nom = paquet.find(it.readText())?.groupValues?.get(1).orEmpty()
            nom.replace('.', '/') to it.name
        }
        val analyseur = DocumentBuilderFactory.newInstance()
        analyseur.setFeature(
            "http://apache.org/xml/features/nonvalidating/load-external-dtd",
            false
        )
        val rapportXml = analyseur.newDocumentBuilder().parse(rapport.get().asFile)
        val couverture = rapportXml.documentElement.elements("class").associate { classe ->
            classe.getAttribute("name") to classe.elements("method").associate {
                (it.getAttribute("name") to it.getAttribute("desc")) to it
            }
        }
        val manques = sortedSetOf<String>()
        var nombre = 0
        ZipFile(archive.get().asFile).use { jar ->
            for (entree in jar.entries().asSequence().filter { it.name.endsWith(".class") }) {
                val classe = entree.name.removeSuffix(".class")
                if (classe.substringAfterLast('/').startsWith("ComposableSingletons$")) continue
                val dossier = classe.substringBeforeLast('/', "")
                val visites = ComposablesCompiles()
                val lecteur = ClassReader(jar.getInputStream(entree).use { it.readBytes() })
                lecteur.accept(visites, ClassReader.SKIP_FRAMES)
                val source = visites.source ?: continue
                val fichier = fichiers[dossier to source] ?: continue
                for (composable in visites.methodes.filter { it.aEssayer }) {
                    nombre++
                    val nom = composable.nom
                    val methode = couverture[classe]?.get(nom to composable.signature)
                    val joue = methode?.elements("counter")?.any {
                        it.getAttribute("type") == "METHOD" && it.getAttribute("covered") == "1"
                    } ?: false
                    if (joue) continue
                    val position = methode?.getAttribute("line")?.toIntOrNull() ?: composable.ligne
                    val nomParcours = "${fichier.nameWithoutExtension}ParcoursTest.kt"
                    val parcours = "interface/src/essais/kotlin/$dossier/$nomParcours"
                    val projet = racine.get().asFile.toPath()
                    val emplacement = projet.relativize(fichier.toPath())
                    manques += "$emplacement:$position — composable « $nom » jamais exécuté. " +
                        "Écrivez ou complétez $parcours."
                }
            }
        }
        check(manques.isEmpty()) { manques.joinToString("\n") }
        logger.lifecycle("Composables exécutés par les essais : $nombre.")
    }
}
