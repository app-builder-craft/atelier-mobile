# Coque Android

Ouvrez ce dossier comme projet Gradle dans Android Studio. Le module `interface`
porte l’application. Le moteur et son raccord sont fournis par l’atelier.

Lancez `./verifier` avec le JDK 21, la plateforme Android 37.0 et les outils
36.1.0. La commande vérifie le format, Lint, les essais JVM et la frontière,
puis produit un APK release non signé sous `interface/build/outputs/apk/`.
Pour corriger le format, lancez `./gradlew formater --no-daemon`. Le rapport
texte indiqué par Lint contient la liste complète des erreurs.

[Guide de réalisation](AGENTS.md)
