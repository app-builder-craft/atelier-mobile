package atelier.fabrication

import java.util.jar.JarFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

abstract class VerifierAppels : DefaultTask() {
    @get:Classpath
    abstract val classes: ConfigurableFileCollection

    @get:InputFile
    abstract val operations: RegularFileProperty

    @get:InputDirectory
    abstract val journaux: DirectoryProperty

    @TaskAction
    fun verifier() {
        val index = operations.get().asFile.readLines().associate { ligne ->
            val (methode, operation, nature) = ligne.split('\t')
            methode to (operation to (nature == "écriture"))
        }
        val observations = journaux.get().asFile.listFiles().orEmpty()
            .flatMap {
                it.readLines()
            }.groupBy({ it.substringBefore('\t') }, { it.substringAfter('\t') })
        val erreurs = sortedSetOf<String>()
        for (fichier in classes.files) verifierArchive(fichier, index, observations, erreurs)
        if (erreurs.isNotEmpty()) {
            throw GradleException(erreurs.joinToString("\n", "Opérations à éprouver :\n"))
        }
    }

    private fun verifierArchive(
        fichier: java.io.File,
        index: Map<String, Pair<String, Boolean>>,
        observations: Map<String, List<String>>,
        erreurs: MutableSet<String>
    ) {
        JarFile(fichier).use { archive ->
            for (entree in archive.entries().asSequence().filter { it.name.endsWith(".class") }) {
                val source = archive.getInputStream(entree).use(::ClassReader)
                source.appels { proprietaire, methode ->
                    val (operation, ecriture) =
                        index["$proprietaire ${methode.removeSuffix("\$default")}"] ?: return@appels
                    val vues = observations[operation].orEmpty()
                    val manque = if (ecriture) {
                        listOf("accepté", "refusé").filterNot { it in vues }
                    } else {
                        listOf("vu").filterNot { it in vues }
                    }
                    if (manque.isNotEmpty()) {
                        val classe = source.className.replace('/', '.')
                        erreurs += "$operation — $classe : manque ${manque.joinToString(" et ")}"
                    }
                }
            }
        }
    }
}

private fun ClassReader.appels(traiter: (String, String) -> Unit) {
    accept(
        object : ClassVisitor(Opcodes.ASM9) {
            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String,
                signature: String?,
                exceptions: Array<out String>?
            ): MethodVisitor = object : MethodVisitor(Opcodes.ASM9) {
                override fun visitMethodInsn(
                    opcode: Int,
                    owner: String,
                    name: String,
                    descriptor: String,
                    isInterface: Boolean
                ) {
                    traiter(owner, name)
                }

                override fun visitInvokeDynamicInsn(
                    name: String,
                    descriptor: String,
                    bootstrapMethodHandle: Handle,
                    vararg bootstrapMethodArguments: Any
                ) {
                    bootstrapMethodArguments.filterIsInstance<Handle>().forEach {
                        traiter(it.owner, it.name)
                    }
                }
            }
        },
        ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES
    )
}
