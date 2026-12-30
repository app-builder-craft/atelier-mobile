package atelier.mobile.interfaceui

import atelier.mobile.moteur.Droit
import atelier.mobile.moteur.Ordre
import atelier.mobile.moteur.Service

suspend fun temoin(service: Service) {
    service.parcourir()
    service.peut(Droit.PORT_MODIFIER)
    Ordre(id = "7")
}
