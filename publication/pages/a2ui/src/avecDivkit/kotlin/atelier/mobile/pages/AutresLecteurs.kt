package atelier.mobile.pages

import atelier.mobile.pages.communes.LecteurPage
import atelier.mobile.pages.divkit.lireDivkit

internal val autresLecteurs = mapOf("application/json" to LecteurPage(::lireDivkit))
