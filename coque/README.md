# Coque Android

Ouvrez ce dossier dans Android Studio. Le module `interface` porte l’application.
Lancez `./verifier` avec le JDK 21, la plateforme Android 37.2 et les outils
37.0.0. Vous obtenez les résultats du format, de Lint, des essais JVM et de
la frontière, puis l’APK release non signé sous `interface/build/outputs/apk/`.
Pour corriger le format, lancez `./gradlew formater --no-daemon`.

[Guide de réalisation](AGENTS.md)

## Écrire un parcours

Dans une coque raccordée, placez les parcours partagés dans
`interface/src/essais/kotlin`. Ouvrez l’activité habituelle et utilisez ses
libellés visibles. Programmez les réponses typées sur `parcours.faux` avant
`ouvrir()` si l’écran appelle le service. Par exemple, avec le contrat Luth,
`parcours.faux.luth.consulter(instrument)` programme la fiche. Après le geste,
vérifiez la fiche affichée et le chemin de la requête dans `parcours.faux.appels`.

Ce témoin complet utilise l’accueil de la coque et vérifie sa recréation.
L’atelier le joue sur la JVM et sur Android.

```kotlin
package atelier.mobile.interfaceui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import atelier.mobile.essai.ParcoursAndroid
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ParcoursTemoinTest {
    @get:Rule val parcours = ParcoursAndroid(ActivitePrincipale::class.java)

    @Test
    fun accueilApresRecreation() {
        parcours.ouvrir()
        val accueil = parcours.compose.onNodeWithText(parcours.texte(R.string.accueil))
        accueil.assertIsDisplayed()
        parcours.recreer()
        accueil.assertIsDisplayed()
    }
}
```

## Vérifier l’interface

- `./verifier` relève les opérations dans les classes compilées et les compare aux
  requêtes reçues au transport. Chaque écriture appelée doit avoir une réponse
  HTTP acceptée et une refusée. Le faux service reste dans les sources d’essai.
- Les parcours tournent en clair et en sombre à 200 %. `./verifier-telephone`
  les joue dès Android 9. AndroidX contrôle les noms et les cibles des actions
  à partir d’Android 14. La commande affiche un avis sur les versions antérieures.
- Défilez avec le clavier ouvert à 200 %. Vérifiez le contraste sur le fond réel.
  Avec TalkBack, écoutez l’ordre de lecture et le motif d’une erreur de champ.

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
