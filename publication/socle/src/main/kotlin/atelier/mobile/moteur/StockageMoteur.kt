package atelier.mobile.moteur

import java.io.File

@JvmSynthetic
internal fun dossierMoteur(dossierSansSauvegarde: File): File =
    dossierSansSauvegarde.resolve("moteur")
