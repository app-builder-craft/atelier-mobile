# Coque Android

Ouvrez ce dossier comme projet Gradle dans Android Studio. Le module `interface`
porte l’application. Le moteur et son raccord sont fournis par l’atelier.

Lancez `./verifier` avec le JDK 21, la plateforme Android 37.0 et les outils
36.1.0. La commande vérifie le format, Lint, les essais JVM et la frontière,
puis produit un APK release non signé sous `interface/build/outputs/apk/`.
Pour corriger le format, lancez `./gradlew formater --no-daemon`. Le rapport
texte indiqué par Lint contient la liste complète des erreurs.

[Guide de réalisation](AGENTS.md)

## Éprouver les écrans raccordés au service

Les parcours de `interface/src/essais/kotlin` sont communs à la JVM et à
Android. Utilise `@RunWith(AndroidJUnit4::class)` et une règle
`ParcoursAndroid(ActivitePrincipale::class.java)`. Dans chaque parcours, règle
`parcours.faux` avant `parcours.ouvrir()`, puis agis sur `parcours.compose`
avec les libellés visibles ou les descriptions d’accessibilité. Utilise le
point d’entrée normal `obtenirService()` dans l’activité.

Le dossier `moteur/build/generated/essais-moteur` contient les réponses
fabriquées en même temps que le client. Par exemple, si le contrat est
`luth`, `faux.luth.consulter(instrument)` met en file un succès typé.
`faux.luth.modifier(ReponseFactice.Refus("Corrigez la saisie",
mapOf("nom" to "Nom déjà pris")))` met en file un refus. Le même appel accepte
`DroitManquant` (HTTP 403), `SessionFermee` (HTTP 401) ou `Coupure`.
`attendre = 500` retarde la réponse de 500 ms. `faux.parDefaut { … }` donne
une réponse réutilisable après la file. Sans réponse, le parcours échoue.
Le journal `faux.appels` expose l’opération, le chemin, la requête et le
corps texte envoyé. Pour provoquer le refus local du moteur avant tout
envoi, construis la réponse de connexion sans le droit correspondant.

Vérifie l’effet dans l’interface et le chemin, les paramètres ou le corps
du transport selon le parcours. Un succès affiché ne prouve pas un envoi.
`./verifier` exige une trace de chaque opération appelée par l’interface,
et un succès HTTP ainsi qu’un refus HTTP pour chaque écriture. Les méthodes
HTTP GET, HEAD, OPTIONS et TRACE sont traitées comme des lectures. La
réflexion et les appels effectués dans les bibliothèques externes sont
hors du périmètre de lecture des classes de l’interface.

La règle rejoue le parcours en clair et en sombre à 200 %, puis recrée
l’activité. Appelle `parcours.recreer()` au point du parcours où tu veux
vérifier une saisie ou une destination précise. Sur un appareil Android
14 ou plus, `./verifier-telephone` joue les mêmes sources et active les
contrôles d’accessibilité Android pour le nom et la cible des actions. La
commande ajuste temporairement l’échelle de police de l’appareil et la
rétablit après l’essai. La lisibilité, le geste TalkBack et les écrans que
les parcours n’ouvrent pas restent à examiner.

Ktor MockEngine simule les échanges du client réel. AndroidX Test exécute
les mêmes parcours avec ActivityScenario sur les deux cibles. Robolectric
fournit Android sur la JVM. Compose UI Test lance les gestes et ses
contrôles Android d’accessibilité. ASM lit les instructions des classes
compilées. Ces bibliothèques de test ou de construction restent hors de
l’APK de l’application.
