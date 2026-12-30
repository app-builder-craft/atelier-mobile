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
existe. Confiez au raccord Android le réseau, y compris les médias distants, et l’accès aux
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

L’atelier place les contrats dans `moteur/contrats/<nom>.json`. Gradle
fabrique les clients, les modèles et les droits à chaque changement.
À l’entrée de l’application, appelez `context.obtenirService()` (import
`atelier.mobile.android.obtenirService`) depuis une coroutine et transmettez
le `Service` obtenu à l’écran ou au `ViewModel`. Il est commun à toute
l’application. Avec plusieurs contrats, utilisez
`service.reservations.reserver(Demande(...))` et le paquet du service.

Passez l’`Uri` du contenu choisi à `context.lireFichier(uri)`. Le résultat
est une `PieceJointe` à passer au formulaire ou à l’opération de dépôt.
Présentez un échec si la préparation renvoie `null`. Le raccord ouvre le
fichier au moment de l’envoi et le transmet en flux. Un téléchargement
renvoie un `Fichier` dont les octets sont conservés en mémoire. Lancez
`ActivityResultContracts.CreateDocument(fichier.type)` avec `fichier.nom`
comme nom proposé, puis transmettez l’`Uri` choisi et le fichier à
`context.enregistrerFichier(uri, fichier)`. Les deux fonctions sont
dans `atelier.mobile.android`.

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

Le service valide les valeurs et fournit le statut de chaque refus, avec
`message` et `champs` quand ils sont disponibles. Les modèles JSON acceptent
les champs inconnus et les nouveaux états textuels. Pour un champ facultatif
nullable, `Champ.Absent` omet la clé et `Champ.Present(null)` envoie un nul.
Le journal de fabrication explique chaque opération écartée.
Après une écriture `Injoignable`, relisez l’état du service avant de proposer
de recommencer, car il a peut-être reçu la demande.

`moteur/session.json` décrit la session commune. Observez `service.session`
pour la personne, l’arbre de menu et les droits, et `service.etape` pour
afficher la saisie d’un code ou une obligation avant de continuer. Utilisez
`service.peut(Droit.RESERVATIONS_CREER)` pour présenter une action.

`stockage` vaut `"memoire"` par défaut. Avec `"appareil"`, l’aperçu chiffré
restaure immédiatement la personne, le menu, ses actions et les droits. Le
service reste le juge de chaque appel et un 401 sur un appel protégé efface
l’aperçu. Vous pouvez déclarer
`"refresh": {"operation_ref": {"operation_id": "sessionCourante"}}` dans
`session.json` (avec les champs de producteur requis par la version du
protocole). Ce GET authentifié sans arguments rafraîchit la personne, le
menu et les droits en arrière-plan au retour. Le moteur garde le jeton
précédent si la réponse ne contient pas de nouveau jeton au pointeur de
session. L’écran peut aussi appeler `service.actualiserSession()` quand le
protocole fournit cette opération. Utilisez la sortie prévue par le
protocole ou `service.fermerSession()` pour une sortie locale.

### Construire pour un service local

Les contrats portent les adresses HTTPS de publication. Avec un contrat
`port.json`, passez `-PadresseLocale.port=http://10.0.2.2:8080` à Gradle
pour joindre la machine hôte depuis l’émulateur en debug. Sur un téléphone
de mise au point, `127.0.0.1` est aussi accepté avec un port relié par
`adb reverse`. Les variantes release utilisent les adresses des contrats.
La permission `INTERNET` est fournie par le raccord lorsqu’il y a un contrat.

## Dépendances

- Activity Compose relie l’activité Android à l’interface Compose.
- Compose BOM aligne les versions des bibliothèques Compose.
- Compose Foundation fournit la disposition, les marges et le thème système.
- Compose UI fournit les modificateurs et l’accès Compose aux ressources Android.
- Material 3 fournit le thème clair et sombre, la surface et la typographie.
- OkHttp assure le transport Android des clients Ktor lorsqu’un contrat est présent.
- JUnit exécute les essais sur la JVM, sans appareil.
- ktlint vérifie et corrige le format des sources et scripts Kotlin.
- Forbidden APIs contrôle les références réseau et stockage dans le bytecode de l’interface.
- Lint API compile la règle qui signale les textes Compose en dur dans l’éditeur et en CI.

Voir [les recommandations d’architecture Android](https://developer.android.com/topic/architecture/recommendations)
et [les aides Android pour les agents](https://developer.android.com/tools/agents/android-skills/browse).
