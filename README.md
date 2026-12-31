# atelier-mobile

Un atelier pour qu'une IA construise une application Android, en Kotlin avec Compose, à partir d'un besoin confirmé par son propriétaire.

Il est repris de l'[atelier front](https://github.com/app-builder-craft/atelier-front) :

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

Depuis `coque/` ou une application créée, `./versions` indique les mises à jour
stables. Les informations de version restent en dehors de `./verifier`.
Dans l’interface, Kotlin traite les avertissements en erreurs. Si une API
dépréciée reste indispensable, utilisez un `@Suppress("DEPRECATION")` au plus
près de l’appel avec un commentaire qui explique sa nécessité.

Dependabot examine la coque et les workflows de l’atelier chaque semaine.
Chaque application reçoit son propre réglage. GitHub sait lire le catalogue
Gradle standard, renouveler les quatre fichiers du wrapper et mettre à jour
`gradle.lockfile`. L’analyse suit les chemins littéraux d’`includeBuild`, et
cherche les catalogues à la racine du projet analysé. Les deux constructions
incluses de la coque lisent donc le même catalogue `gradle/libs.versions.toml`.
[Écosystèmes pris en charge](https://docs.github.com/en/code-security/reference/supply-chain-security/supported-ecosystems-and-repositories),
[collecte des fichiers Gradle](https://github.com/dependabot/dependabot-core/blob/main/gradle/lib/dependabot/gradle/file_fetcher.rb).

Vérifiez la PR avec `./verifier`. Si le verrou de l’interface est incomplet,
régénérez-le avec `./gradlew :interface:dependencies --write-locks --no-daemon`
depuis la coque ou l’application et ajoutez le résultat à la PR. Ce rattrapage
couvre aussi le [cas signalé d’un catalogue dans un sous-répertoire](https://github.com/dependabot/dependabot-core/issues/15309).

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

Pour une ancienne application, identifiez le commit exact de sa coque et
commitez son SHA dans `.atelier-revision` à la racine de l’application.
Lancez ensuite `./verifier` depuis l’application. Dans un dépôt commun,
installez le workflow d’application sous `.github/workflows/` à la racine
du dépôt et faites lancer `./verifier` dans le dossier Android.

## Suivre un service

Depuis l’application, lancez `./suivre-service luth "/chemin/Nouveau contrat.json"`
pour voir les changements. Relancez avec `--adopter` pour remplacer le seul
contrat choisi. Adaptez les appels et les parcours concernés, puis lancez
`./verifier`.
