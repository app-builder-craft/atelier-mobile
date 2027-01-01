# atelier-mobile

Un atelier pour qu'une IA construise une application Android, en Kotlin avec Compose, à partir d'un besoin confirmé par son propriétaire.

Il est repris de l'[atelier web](https://github.com/app-builder-craft/atelier-web) :

1. Un briefing complet, mené par exemple avec le skill [`briefing`](https://github.com/app-builder-craft/atelier-skills), se termine par `BESOIN.md`, confirmé par le propriétaire.
2. L'IA lit ce que le service publie.
3. L'atelier fournit le moteur : connexion, appels, droits, erreurs.
4. L'IA dessine les écrans, aidée par des skills.
5. Les contrôles passent, puis l'application est essayée sur un vrai téléphone.
6. L'application suit le service quand il change.

Ce que fait une application vient toujours de son besoin, jamais de l'atelier. Ce dépôt ne contient aucune application : ses essais utilisent des exemples inventés.

`./verifier-aides-google` compare les copies épinglées au dépôt Google et affiche
les écarts. Les chemins et les arbres épinglés sont dans le guide de la coque.
La mise à jour se fait après revue et construction.

Pour afficher une image distante, si le contrat propose une réponse binaire
`image/png` ou `image/jpeg`, le moteur renvoie déjà un `Fichier`. L’interface
peut décoder ses octets hors du fil principal, à la taille utile, puis afficher
le bitmap avec Compose. Le téléchargement entier tient en mémoire. Si le
service fournit seulement une URL, le plus petit ajout est une opération
binaire par identifiant dans le contrat du service. Le raccord garde ainsi la
maîtrise de l’origine. Si le service ne peut fournir cette opération, le raccord
Android devrait lire ces URL sur les origines déclarées, avec une limite d’octets
et une vérification du type avant de rendre un `Fichier`.

## À jour dans l’atelier et dans chaque application

La coque déclare la version de l’atelier dans `gradle/libs.versions.toml`.
Gradle lit les pièces publiques de GitHub Releases en Ivy, avec un verrou
strict et des empreintes SHA-256 pour les pièces de l’atelier.
`./creer.sh` prépare le verrou et les empreintes de la version publiée.
Lancez ensuite `./verifier` dans l’application. Pour essayer les sources
courantes de l’atelier dans une copie jetable :

```bash
./essayer-atelier /chemin/application
```

L’atelier livre le socle JVM, le raccord Android et un lecteur de pages parmi
deux, selon les réglages. Les sources accompagnent les binaires. Le plugin et
le JAR de règles Lint partagent le même numéro. Les contrats et le client fabriqué
restent propres à l’application. Le socle et le client JVM compilent avec les
API Java 11, et Android 11 est le minimum. Les API Gradle d’Android servent
à raccorder le plugin aux variantes et à leurs classes. Elles restent sur le
poste de construction.

Dependabot Gradle suit le catalogue standard et les dépendances dont il sait
interroger le dépôt. Les pièces Ivy à plat ne donnent pas d’index de versions
à Dependabot Gradle. Pour changer le numéro de l’atelier, lisez les notes
de livraison et lancez `./actualiser-atelier X.Y.Z`. Relisez le verrou et les
empreintes, puis lancez `./verifier`.
[Écosystèmes pris en charge](https://docs.github.com/en/code-security/reference/supply-chain-security/supported-ecosystems-and-repositories).

Chaque application reçoit le niveau d’essai dans
`interface/src/essais-jvm/resources/robolectric.properties` et le SDK
instrumenté dans l’alias `sdk-robolectric` de son catalogue Gradle. Les deux
dépendances figurent dans le groupe Dependabot `essais-android`. Lancez les
parcours JVM de l’application dans la PR pour vérifier la paire. Si la PR
propose un SDK destiné à un autre niveau d’API ou oublie la mise à jour
associée, reprenez la coordonnée de `DefaultSdkProvider` pour le niveau
choisi dans le tag de Robolectric. Changez `sdk` seulement lorsque vous
souhaitez aussi changer le niveau exercé.
[Source du fournisseur de SDK](https://github.com/robolectric/robolectric/blob/robolectric-4.18.1/robolectric/src/main/java/org/robolectric/plugins/DefaultSdkProvider.java).

## Mettre l’application à jour

Depuis l’atelier, lancez `./mettre-a-jour "/chemin/Projet/Appli Android"`
pour lire le plan, puis relancez avec `--appliquer`. Le dépôt doit être
propre. Résolvez un conflit avec `git cherry-pick --continue` après
`git add`, ou annulez avec `git cherry-pick --abort`.

Si le numéro de l’atelier change, lancez `./actualiser-atelier` et
`./verifier` depuis l’application. Commitez le verrou et les empreintes.
Dans un dépôt commun, faites lancer `./verifier` dans le dossier Android.

## Suivre un service

Depuis l’application, lancez `./suivre-service luth "/chemin/Nouveau contrat.json"`
pour voir les changements. Relancez avec `--adopter` pour remplacer le seul
contrat choisi. Adaptez les appels et les parcours concernés, puis lancez
`./verifier`.

## Publier

Donnez un nouveau numéro à `atelier` dans `coque/gradle/libs.versions.toml`
à chaque changement dans `publication/` ou dans le catalogue. La CI refuse
de réutiliser l’étiquette d’un contenu différent. Après les contrôles d’un
push sur `main`, la CI publie les pièces Ivy essayées, avec le seul
`GITHUB_TOKEN`. Relancez la tâche si elle a laissé un brouillon. Une correction
d’une livraison publiée prend un nouveau numéro.

Le titulaire active une fois les [livraisons immuables](https://docs.github.com/en/rest/repos/repos#enable-immutable-releases) avec

`gh api -X PUT repos/app-builder-craft/atelier-mobile/immutable-releases`
