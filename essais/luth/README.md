# Luth

Besoin d’essai. « Après connexion, je veux chercher des instruments par nom dans
un catalogue paginé, consulter leur fiche et, selon mes droits, créer ou modifier
une fiche. »

## Démarrer

- Lance `python3 essais/luth/serveur.py --port 8080`. Le service est sur
  `http://127.0.0.1:8080/api`. Chaque lancement repart des mêmes neuf instruments.
- Copie `contrats/luth.json` dans `moteur/contrats/` et `session.json` dans
  `moteur/` de la coque. Lance la fabrication indiquée dans son `AGENTS.md`.
  Construis le debug avec `-PadresseLocale.luth=http://127.0.0.1:8080/api`.
  Sur un téléphone USB ou un émulateur, lance auparavant
  `adb -s <serial> reverse tcp:8080 tcp:8080` avec le numéro de série indiqué
  par `adb devices`. Sur l’hôte JVM, le service est joignable directement.
- Les comptes fictifs `lecture` et `edition` ont le mot de passe `essai`.
  Le service fournit le menu imbriqué et les droits. Le groupe `/atelier`
  contient le catalogue `/catalogue`. La suppression figure au contrat et dans
  les droits d’édition. Son usage relève du besoin.
- `GET /api/instruments?nom=Violon&page=1` renvoie jusqu’à quatre lignes.
  `suivante: null` marque la fin. Les deux violons ont des identifiants distincts.
- Pour reproduire le contrat, place Node 26.13.1 dans `PATH` et lance
  `./essais/luth/lire-contrat /chemin/vers/atelier-front`. La commande du front
  `bun run read:service` lit l’OpenAPI 3.1.1. Le protocole de session est fourni
  séparément.

## Piloter le faux service

`GET /__luth` renvoie les appels reçus, dans l’ordre d’arrivée, avec méthode,
chemin après `/api`, paramètres et champs envoyés pour un instrument. Les
identifiants de connexion, mots de passe et jetons sont exclus du journal.

Envoie un JSON à `POST /__luth` (HTTP 204). Par exemple,
`{"effet":"ralentir","methode":"GET","chemin":"/instruments","nom":"Luth"}`
retarde d’une seconde la prochaine recherche correspondante. Omettre `nom`
fait correspondre toute requête du chemin choisi.

| Commande | Effet |
| --- | --- |
| `effet: ralentir` | Répond après une seconde, en laissant les autres appels avancer. |
| `effet: couper` | Applique l’appel puis coupe avant la réponse. |
| `effet: refuser` | Refuse l’écriture avec HTTP 422 et une erreur sur `nom`. |
| `effet: fermer` | Révoque le jeton de l’appel protégé et renvoie HTTP 401. |
| `{"personne":"edition","droits":["modifier"]}` | Remplace les droits du compte. Une lecture du profil publie le nouvel état. |

Les incidents sont consommés une seule fois. Lance `./essais/luth/verifier`
pour essayer le serveur en HTTP sur un port local éphémère.
