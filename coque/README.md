# Coque Android

Ouvrez ce dossier dans Android Studio. Le module `interface` porte l’application.
Lancez `./verifier` avec le JDK 21, la plateforme Android 37.2 et les outils
37.0.0. Vous obtenez les résultats du format, de Lint, des essais JVM et de
la frontière, puis l’APK release non signé sous `interface/build/outputs/apk/`.
Pour corriger le format, lancez `./gradlew formater --no-daemon`.

## Suivre un service

Faites produire le nouveau contrat hors de `moteur/contrats/` par l’atelier
front avec Node 26 et `bun run read:service --openapi … --service … --out …`.
Depuis la coque, lancez `./suivre-service luth /chemin/nouveau.json` avec
Python 3.9 ou ultérieur. Ici, `luth` désigne `moteur/contrats/luth.json`.

Le rapport place les opérations utilisées qui disparaissent et les droits
retirés en tête. Il signale aussi les changements de comportements et de
données que Kotlin peut accepter sans erreur. Les fichiers sont des pistes
tirées des appels avec récepteur repérable, des imports, des droits et des
liaisons de session. Les appels indirects et les récepteurs dont le type est
inféré peuvent échapper au repérage. `--tout` détaille les opérations résumées
sur la dernière ligne. La comparaison est en lecture seule.

Après décision, lancez `./suivre-service --adopter luth /chemin/nouveau.json`.
Le fichier de contrat est remplacé en une opération atomique. Lancez ensuite
`./verifier`, corrigez les usages concernés et essayez les parcours indiqués
par le rapport. Revenez au contrat suivi par Git avec
`git restore -- moteur/contrats/luth.json` si vous décidez de revenir à la
version précédente.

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
  les joue dès Android 11. AndroidX contrôle les noms et les cibles des actions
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

## Rendre le contrôle obligatoire sur GitHub

La coque livre `.github/workflows/verify.yml`. Sur chaque demande de fusion,
la tâche `verify` lance `./verifier` avec Java 21 et le SDK Android du
runner. Commitez ce fichier dans le dépôt de l’application puis ouvrez une
PR d’essai pour que GitHub enregistre le contrôle. Une personne qui administre
le dépôt ouvre ensuite **Settings → Branches**, ajoute une règle de
protection pour la branche cible (par exemple `main`), exige les demandes de
fusion et active **Require status checks to pass before merging**. Elle
sélectionne `verify` de GitHub Actions et enregistre la règle. Gardez ce nom
unique parmi les tâches du dépôt.

Si le contrôle doit s’imposer aussi aux administrateurs, activez **Do not
allow bypassing the above settings**. Vérifiez la règle avec une PR qui fait
échouer `./verifier`, puis avec sa correction. Réservez la revue des
changements au workflow et aux contrôles à leurs responsables. Ces réglages
se font dans le dépôt de l’application avec votre accord.
[Configuration d’une règle de protection](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/managing-a-branch-protection-rule).

## Ouvrir une page A2UI

Dans `gradle.properties`, ajoute `pagesA2ui=lanterne,lire-page,agir-page`.
Le réglage nomme `moteur/contrats/lanterne.json`, le GET et le POST. Exporte les deux
opérations avec accès Bearer pour toute session complète et contrôle du chemin côté service.
Le GET et le POST déclarent HTTP 200 avec un tableau `application/a2ui+json`.
Le POST reçoit le message d’action officiel sous ce même média ou sous `application/json`, selon le contrat. Pour les chemins imbriqués,
les deux opérations peuvent prendre `chemin` en query sur `/pages` et `/pages/actions`.
La version annoncée par l’application est son `versionCode` dans le `User-Agent`.
Régénère le verrou facultatif avec `./gradlew :interface:dependencies --write-locks --no-daemon`.

Donne la priorité à tes écrans natifs. Pour le reste du menu autorisé, appelle
`service.PageDecrite(chemin, modifier, indisponible = { revenirAuMenu() }, ouvrir = { naviguer(it) })`
(import `atelier.mobile.pages.PageDecrite`), sous ton `MaterialTheme`. Le navigateur de
l’application vérifie la destination actuelle et gère le retour. Donne au lecteur l’espace dont
il a besoin et, si la page ne contient pas de liste, le défilement approprié.

Publie une surface Basic v0.9 ou v0.9.1 par réponse. Envoie `createSurface` en premier, puis
`updateComponents` et, si nécessaire, `updateDataModel` à la racine, dans l’un ou l’autre ordre.
Le profil de l’atelier accepte
Row, Column, List en racine à enfants explicites, Card, Divider, Text, Icon, Button, TextField et CheckBox.
Les liaisons ciblent des valeurs scalaires absolues. Un bouton émet un événement avec ses
liaisons, ou appelle `openUrl` avec un chemin littéral du menu. L’enfant du bouton est un
texte ou une icône. Garde en natif les pages avec une image ou une longue liste issue des données.
Les médias, les gabarits de liste, les calculs et les expressions régulières sont exclus.
Budgets par page de 128 Kio décompressés, 128 composants, 16 niveaux de vue et
2 048 caractères par texte. Un 422 porte un `errors` avec des pointeurs vers le modèle
ou vers `/action/context/<clé>`. Les messages de refus s’affichent auprès du champ lié.

Le faux service fabriqué accepte un tableau JSON par opération, par exemple
``faux.lanterne.`lire-page`(document)``, puis ``faux.lanterne.`agir-page`(ReponseFactice.Refus(…))``
ou ``faux.lanterne.`agir-page`(documentMisAJour)``. Vérifie le chemin et le corps dans `appels`.
Dans un parcours, teste un nouveau nom d’action en changeant exclusivement les réponses.

[Material 3 A2UI](https://developer.android.com/jetpack/androidx/releases/compose-material3)
fournit le catalogue Android et son rendu. A2UI Engine donne accès au modèle de saisie. Material 3 1.5.0 garantit les API utilisées par cet
alpha. Lifecycle ViewModel conserve le brouillon en mémoire à la recréation de l’activité.
Lifecycle Compose relit aux retours au premier plan. Kotlinx Serialization valide la forme
bornée du document et écrit le message réseau. [Cycle de vie du ViewModel](https://developer.android.com/topic/libraries/architecture/viewmodel)
