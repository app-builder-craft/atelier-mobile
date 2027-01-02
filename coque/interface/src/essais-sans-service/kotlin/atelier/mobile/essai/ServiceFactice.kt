package atelier.mobile.essai

import android.app.Application

class ApplicationEssais : Application() {
    internal var service: Unit? = null
}

class ServiceFactice : AutoCloseable {
    internal val service = Unit

    internal fun relireSession(): Unit = error("L’application ne déclare aucun contrat de service.")

    override fun close() = Unit
}
