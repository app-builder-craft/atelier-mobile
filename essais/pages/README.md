# Documents du studio des lucioles

Les fichiers `studio-*-2026-12-31.json` sont les corps HTTP capturés le 31 décembre 2026
sur le studio Go d’atelier-backend à la révision `3875ba5`, après publication avec
`essais/publier-pages.mjs` et chargement du jeu de données du studio.
La session de Nora reçoit `GET /pages/annonce` et `GET /pages/reservation` en version 18.
`./essais/pages/verifier` soumet ces corps au même lecteur que l’application.

Le parcours `langues.py` utilise le contrat de `preparer` et un service local
bilingue. Crée le témoin avec `preparer <projet> --langues en`, puis prépare
l’atelier avec `essais/livraison/preparer`. Depuis cet atelier, applique
`langues.preparer(Path("<projet>"))` avec `PYTHONPATH=essais/pages` avant de
compiler `:interface:assembleDebug -PadresseLocale.lanterne=http://127.0.0.1:18749`.
Lance `python3 essais/pages/langues.py <apk> <preuves> --port 18749 --allemand`
avec un AVD API 36 Google APIs. Les captures accompagnent le parcours.
