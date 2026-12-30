# Essai JVM de l’interface

Lance `./essais/interface/verifier` avec le JDK et le SDK du README de la coque.
La commande crée une copie temporaire, compile le code exact du skill, exerce
les transitions du `ViewModel` avec le client généré et un transport contrôlé,
puis construit l’APK release. Robolectric exerce un geste Compose à travers
Navigation 3, un `ViewModel` de destination et une stratégie adaptive.

Pour examiner la copie, lance `./essais/interface/preparer /chemin/neuf`.
Le script active les alias optionnels pour les éprouver ensemble. Un produit
reprend seulement les alias requis par son code et écrit ses scénarios.
Le script `interface/essais.gradle.kts` de la coque fournit le SDK JVM par Gradle.
L’essai Compose est dans `src/testDebug`, avec son activité hôte en debug.

Le témoin d’envoi essaie le transport factice généré. Le second passage écarte
ce scénario et doit signaler les deux issues manquantes de son écriture.
