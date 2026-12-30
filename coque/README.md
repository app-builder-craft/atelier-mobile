# Commencer une interface Android

Ouvrez cette copie dans Android Studio comme projet Gradle. Remplacez l’écran
`Accueil` dans `interface/src/main/java/atelier/mobile/interfaceui/`. Faites
évoluer dans ce module les écrans, leur thème Material 3 et les ressources,
y compris l’icône provisoire `drawable/icone_coque.xml`.
Placez les textes français et les descriptions d’accessibilité dans
`interface/src/main/res/values/strings.xml` et lisez-les avec `stringResource`.
Le fond est bord à bord. Gardez les contenus utiles dans les marges de sécurité.

Le module `moteur` est réservé à l’atelier. Passez par son API publique lorsqu’elle
sera fournie pour les appels, la session, les droits et les données. Laissez à
l’atelier le manifeste de sécurité, les politiques XML, le catalogue, le verrou
Gradle et les contrôles. Les modules partagent le processus et les permissions
Android. La frontière est vérifiée à la construction.

Avec le JDK 21, la plateforme Android 37.0 et les outils 36.1.0, lancez
`./verifier`. Cette commande contrôle le format Kotlin, traite les avertissements
Lint comme des erreurs, exécute les essais JVM, examine les références de
l’interface et produit un APK release non signé et réduit par R8.
Pour corriger le format, lancez `./gradlew formater --no-daemon`.
En cas d’échec de Lint, la console ne montre que la première erreur. Lisez toutes
les autres dans le rapport texte dont elle donne le chemin.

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
