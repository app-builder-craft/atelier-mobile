# atelier-mobile

Un atelier pour qu'une IA construise une application Android, en Kotlin avec Compose, à partir d'un besoin décrit en quelques mots.

Il est repris de l'[atelier front](https://github.com/app-builder-craft/atelier-front) :

1. Le besoin est décrit.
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
