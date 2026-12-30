# Commencer une interface Android

Ouvrez cette copie dans Android Studio comme projet Gradle. Remplacez l’écran
`Accueil` dans `interface/src/main/java/atelier/mobile/interfaceui/`. Faites
évoluer dans ce module les écrans, leur thème Material 3 et les ressources,
y compris l’icône provisoire `drawable/icone_coque.xml`.
Placez les textes français et les descriptions d’accessibilité dans
`interface/src/main/res/values/strings.xml` et lisez-les avec `stringResource`.
Le fond est bord à bord. Gardez les contenus utiles dans les marges de sécurité.

Dessinez avec des données fictives et passez les actions par des callbacks.
Par exemple, `Accueil(donneesFictives, surAide = { navigateur.openUri(urlAide) })`
délègue l’ouverture au navigateur avec `LocalUriHandler.current`.

Le module `moteur` est réservé à l’atelier. Utilisez son API publique quand elle
existe. Confiez-lui le réseau, y compris les médias distants, et l’accès aux
fichiers, préférences, bases et contenus du téléphone. Vous pouvez choisir une
photo, transmettre son `Uri`, ouvrir un lien, partager, formater une date et
conserver l’état de l’écran avec `rememberSaveable` ou `ViewModel`. Le moteur
lit le contenu de l’`Uri`. Laissez à l’atelier le manifeste de sécurité, les
politiques XML et les contrôles.

La liste d’interdits repère les erreurs d’une IA pressée et reste contournable par un pirate.

Si un écran exige une bibliothèque, déclarez-la dans
`gradle/libs.versions.toml` et ajoutez son alias dans `interface/build.gradle.kts`.
Lancez `./gradlew :interface:dependencies --write-locks --no-daemon` puis relisez
le verrou de compilation avant de le livrer.

Avant de livrer, lancez `./verifier` avec le JDK 21, la plateforme Android 37.0
et les outils 36.1.0. La commande vérifie le format, Lint, les essais JVM et la
frontière. Elle produit un APK release non signé et réduit par R8.
Pour corriger le format, lancez `./gradlew formater --no-daemon`.
En cas d’échec de Lint, la console ne montre que la première erreur. Lisez toutes
les autres dans le rapport texte dont elle donne le chemin.

## Appeler le service depuis un écran

L’atelier place les contrats canoniques dans `moteur/contrats/<nom>.json`.
Gradle fabrique les clients, leurs modèles et les droits à chaque changement
d’entrée. Avec un service, l’écran appelle directement `service.reserver(Demande(...))`.
Avec plusieurs services, il appelle par exemple `service.reservations.reserver(Demande(...))`.
Les modèles et motifs appartiennent au paquet du service. Les coques équipées
de `moteur/contrat.json` gardent leur entrée directe.

L’écran reçoit `Service` de l’atelier. Appelez ses fonctions `suspend` depuis
un `ViewModel` ou une coroutine liée à l’écran. Kotlin indique les paramètres de
chemin, les listes et les corps attendus. Pour un formulaire, construisez le
modèle avec les champs et les `Fichier` nécessaires. Un téléchargement réussit
avec un `Fichier` qui fournit les octets, le type MIME et le nom si le serveur
l’a envoyé.

```kotlin
suspend fun reserver(service: Service, creneau: String) =
    when (val retour = service.reserver(Demande(creneau))) {
        is ResultatAppel.Succes -> ReservationUi.Confirmee(retour.valeur)
        is ResultatAppel.Refus -> ReservationUi.Refusee(retour.motif)
        ResultatAppel.DroitManquant -> ReservationUi.Interdite
        ResultatAppel.SessionFermee -> ReservationUi.Connexion
        ResultatAppel.RequeteInvalide -> ReservationUi.SaisieInvalide
        ResultatAppel.Injoignable -> ReservationUi.Indisponible
        is ResultatAppel.HorsContrat -> ReservationUi.ReponseInvalide
    }
```

Un refus HTTP fournit toujours son statut. Utilisez `message` et `champs`
quand le service en envoie. Le journal de fabrication explique les opérations
écartées. Leur absence apparaît aussi dans l’autocomplétion et à la compilation.

`moteur/session.json` décrit la session commune. Observez `service.session`
pour la personne, l’arbre de menu et les droits, et `service.etape` pour
afficher la saisie d’un code ou une obligation avant de continuer. Utilisez
`service.peut(Droit.RESERVATIONS_CREER)` pour présenter une action. Le
raccordement réseau Android est réservé à l’atelier.

## Dépendances

- Activity Compose relie l’activité Android à l’interface Compose.
- Compose BOM aligne les versions des bibliothèques Compose.
- Compose Foundation fournit la disposition, les marges et le thème système.
- Compose UI fournit les modificateurs et l’accès Compose aux ressources Android.
- Material 3 fournit le thème clair et sombre, la surface et la typographie.
- JUnit exécute les essais sur la JVM, sans appareil.
- ktlint vérifie et corrige le format des sources et scripts Kotlin.
- Forbidden APIs contrôle les références réseau et stockage dans le bytecode de l’interface.
- Lint API compile la règle qui signale les textes Compose en dur dans l’éditeur et en CI.

Voir [les recommandations d’architecture Android](https://developer.android.com/topic/architecture/recommendations)
et [les aides Android pour les agents](https://developer.android.com/tools/agents/android-skills/browse).
