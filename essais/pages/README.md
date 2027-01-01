# Documents du studio des lucioles

Les fichiers `studio-*-2026-12-31.json` sont les corps HTTP capturés le 31 décembre 2026
sur le studio Go d’atelier-backend à la révision `3875ba5`, après publication avec
`essais/publier-pages.mjs` et chargement du jeu de données du studio.
La session de Nora reçoit `GET /pages/annonce` et `GET /pages/reservation` en version 18.
`./essais/pages/verifier` soumet ces corps au même lecteur que l’application.

Depuis la racine, avec le dépôt Ivy local dans `ATELIER_DEPOT` et l’image
Google APIs correspondante, lance
`python3 essais/pages/langues.py --api 36 --diagnostics /tmp/preuves-langues --talkback`
ou remplace `36` par `30`. Le pilote prépare une coque bilingue, ajoute le
choix AppCompat du témoin, compile et démarre son propre AVD et son service.
Le contrôle TalkBack installe uniquement dans l’AVD l’APK F-Droid épinglé par
son SHA-256. Il consigne l’annonce avec les captures et diagnostics.
