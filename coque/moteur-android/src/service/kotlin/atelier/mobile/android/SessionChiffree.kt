package atelier.mobile.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import atelier.mobile.moteur.StockageSession
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ALIAS = "atelier.mobile.session"
private const val LIMITE = 512 * 1024
private const val IV = 12
private const val TAG = 128

internal class SessionChiffree(dossier: File) : StockageSession {
    private val fichier = AtomicFile(dossier.resolve("session.v1"))

    override fun lire(): ByteArray? {
        val entreeAtomique = try {
            fichier.openRead()
        } catch (_: FileNotFoundException) {
            return null
        }
        return entreeAtomique.use { source ->
            val taille = source.channel.size()
            require(taille in (IV + TAG / 8).toLong()..(LIMITE + IV + TAG / 8).toLong())
            val entree = DataInputStream(source)
            val iv = ByteArray(IV).also(entree::readFully)
            val chiffre = ByteArray(taille.toInt() - IV).also(entree::readFully)
            val cle = requireNotNull(trousseau().getKey(ALIAS, null) as? SecretKey)
            cipher().apply { init(Cipher.DECRYPT_MODE, cle, GCMParameterSpec(TAG, iv)) }
                .doFinal(chiffre)
        }
    }

    override fun ecrire(octets: ByteArray) {
        require(octets.size <= LIMITE)
        val trousseau = trousseau()
        val cle = (trousseau.getKey(ALIAS, null) as? SecretKey) ?: creerCle()
        val chiffrement = cipher().apply { init(Cipher.ENCRYPT_MODE, cle) }
        require(chiffrement.iv.size == IV)
        val chiffre = chiffrement.doFinal(octets)
        val sortie = fichier.startWrite()
        try {
            sortie.write(chiffrement.iv)
            sortie.write(chiffre)
            fichier.finishWrite(sortie)
        } catch (e: Exception) {
            fichier.failWrite(sortie)
            throw e
        }
    }

    override fun effacer() {
        fichier.delete()
        try {
            trousseau().deleteEntry(ALIAS)
        } catch (_: Exception) {
            // Le fichier a déjà été supprimé.
        }
    }

    private fun trousseau() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    private fun creerCle() =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                        ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
            }.generateKey()
}
