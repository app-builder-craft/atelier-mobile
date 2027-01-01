package android.database

import java.io.Closeable

interface Cursor : Closeable {
    fun moveToFirst(): Boolean
    fun getColumnIndex(nom: String): Int
    fun getString(index: Int): String?
}
