package android.content

import android.database.Cursor
import android.net.Uri
import java.io.InputStream
import java.io.OutputStream

// Contrat minimal du fournisseur de documents pour éprouver le raccord sur JVM.
class Context(val contentResolver: ContentResolver)

abstract class ContentResolver {
    abstract fun getType(uri: Uri): String?
    abstract fun query(uri: Uri, colonnes: Array<String>, selection: String?, arguments: Array<String>?, tri: String?): Cursor?
    abstract fun openInputStream(uri: Uri): InputStream?
    fun openOutputStream(uri: Uri, mode: String): OutputStream? = error("Écriture hors scénario")
}
