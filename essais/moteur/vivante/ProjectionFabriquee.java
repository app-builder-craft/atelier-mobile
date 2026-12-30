package atelier.mobile.interfaceui;

import java.util.List;
import java.util.Set;
import atelier.mobile.moteur.Menu;
import atelier.mobile.moteur.SessionActive;

final class ProjectionFabriquee {
    Menu menu() {
        return new Menu("Inventé", "/inventee", List.of("creer"), List.of());
    }

    SessionActive<String, String> session() {
        return new SessionActive<>("Personne fictive", List.of(menu()), Set.of("inventer"));
    }
}
