package atelier.mobile.interfaceui

import atelier.mobile.moteur.SaisieInstrument
import atelier.mobile.moteur.Service

internal suspend fun envoiTemoin(
    service: Service,
    saisie: SaisieInstrument,
) = service.creer(saisie)
