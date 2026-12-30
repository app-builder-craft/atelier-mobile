# Coque Android

Ouvrez ce dossier comme projet Gradle dans Android Studio. Le module `interface`
porte l’application. Le moteur et son raccord sont fournis par l’atelier.

Lancez `./verifier` avec le JDK 21, la plateforme Android 37.2 et les outils
37.0.0. La commande vérifie le format, Lint, les essais JVM et la frontière,
puis produit un APK release non signé sous `interface/build/outputs/apk/`.
Pour corriger le format, lancez `./gradlew formater --no-daemon`. Le rapport
texte indiqué par Lint contient la liste complète des erreurs.

[Guide de réalisation](AGENTS.md)

## Versions et documentation officielle

Lancez `./versions` pour comparer le wrapper et les dépendances Gradle déclarées
aux versions stables. Gradle Versions Plugin consulte les dépôts sans modifier
le projet. Il intervient uniquement dans cette commande. Le BOM Compose et les
bibliothèques qui partagent une version se mettent à jour ensemble.

Si une bibliothèque exige un SDK de compilation plus récent, Gradle indique la version minimale dans le diagnostic de métadonnées AAR.

Après une mise à jour qui touche le classpath de l’interface, régénérez le
verrou si nécessaire avec `./gradlew :interface:dependencies --write-locks --no-daemon`,
puis lancez `./verifier` et ajoutez le verrou mis à jour au même changement.

| Pour dessiner ou tester | Page officielle | Index de la rubrique |
| --- | --- | --- |
| Material 3 | [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3.md.txt) | [Systèmes de design](https://developer.android.com/develop/ui/compose/designsystems/llms.txt) |
| Accessibilité | [Accessibilité dans Compose](https://developer.android.com/develop/ui/compose/accessibility.md.txt) | [Accessibilité](https://developer.android.com/develop/ui/compose/accessibility/llms.txt) |
| Navigation 3 | [Navigation 3](https://developer.android.com/guide/navigation/navigation-3.md.txt) | [Navigation 3](https://developer.android.com/guide/navigation/navigation-3/llms.txt) |
| Listes | [Listes et grilles](https://developer.android.com/develop/ui/compose/lists.md.txt) | [Développer une interface](https://developer.android.com/develop/ui/llms.txt) |
| Formulaires | [Champs de saisie](https://developer.android.com/develop/ui/compose/text/user-input.md.txt) | [Texte dans Compose](https://developer.android.com/develop/ui/compose/text/llms.txt) |
| Essais | [Tester dans Compose](https://developer.android.com/develop/ui/compose/testing.md.txt) | [Essais Compose](https://developer.android.com/develop/ui/compose/testing/llms.txt) |
