"""Service Luth, données et commandes d'essai en mémoire."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import secrets
import socket
from threading import Lock
from time import sleep
from urllib.parse import parse_qs, urlsplit


class Luth(ThreadingHTTPServer):
    def __init__(self, port):
        super().__init__(("127.0.0.1", port), Requete)
        self.verrou = Lock()
        self.journal = []
        self.incidents = []
        self.sessions = {}
        self.droits = {"lecture": [], "edition": ["creer", "modifier", "supprimer"]}
        noms = ("Alto", "Basson", "Clarinette", "Flûte", "Harpe",
                "Luth", "Mandoline", "Violon", "Violon")
        self.instruments = {
            f"i{n:03}": dict(id=f"i{n:03}", nom=nom, famille="Cordes" if n > 4 or n == 1 else "Vents")
            for n, nom in enumerate(noms, 1)
        }
        self.suivant = len(noms) + 1

    def profil(self, personne):
        return {
            "personne": {"nom": personne},
            "chemins": ["/atelier", "/catalogue"],
            "menu": [{"titre": "Atelier", "chemin": "/atelier", "actions": [], "enfants": [
                {"titre": "Catalogue", "chemin": "/catalogue", "actions": self.droits[personne]}
            ]}],
        }

    def appel(self, methode, chemin, query, corps, jeton, incident):
        if methode == "POST" and chemin == "/connexion":
            personne = corps.get("identifiant")
            if not isinstance(personne, str) or personne not in self.droits or corps.get("motDePasse") != "essai":
                return 401, None
            jeton = secrets.token_urlsafe(24)
            self.sessions[jeton] = personne
            return 200, dict(self.profil(personne), jeton=jeton)
        if incident == "fermer":
            self.sessions.pop(jeton, None)
        personne = self.sessions.get(jeton)
        if personne is None:
            return 401, None
        if chemin == "/session":
            if methode == "GET":
                return 200, self.profil(personne)
            if methode == "DELETE":
                del self.sessions[jeton]
                return 204, None

        fiche = re.fullmatch(r"/instruments/(i[0-9]+)", chemin)
        if chemin == "/instruments" and methode == "GET":
            try:
                page = int(query.get("page", ["1"])[0])
                if page < 1:
                    raise ValueError
            except ValueError:
                return 400, None
            nom = query.get("nom", [""])[0].casefold()
            resultats = [i for i in self.instruments.values() if nom in i["nom"].casefold()]
            debut = (page - 1) * 4
            return 200, dict(instruments=resultats[debut:debut + 4],
                             suivante=page + 1 if debut + 4 < len(resultats) else None)
        if fiche and methode == "GET":
            instrument = self.instruments.get(fiche[1])
            return (200, instrument) if instrument else (404, None)

        droit = None
        if chemin == "/instruments" and methode == "POST":
            droit = "creer"
        elif fiche:
            droit = {"PUT": "modifier", "DELETE": "supprimer"}.get(methode)
        if droit is None:
            return 404, None
        if droit not in self.droits[personne]:
            return 403, None
        if fiche and fiche[1] not in self.instruments:
            return 404, None
        if droit == "supprimer":
            del self.instruments[fiche[1]]
            return 204, None
        for champ in ("nom", "famille"):
            valeur = corps.get(champ)
            if not isinstance(valeur, str) or not valeur.strip() or (champ == "nom" and incident == "refuser"):
                return 422, {
                    "type": "champ-invalide",
                    "message": "Vérifiez la saisie.",
                    "errors": [{"field": champ, "message": "Valeur refusée."}],
                }
        identifiant = fiche[1] if fiche else f"i{self.suivant:03}"
        if not fiche:
            self.suivant += 1
        instrument = dict(id=identifiant, nom=corps["nom"], famille=corps["famille"])
        self.instruments[identifiant] = instrument
        return (200 if fiche else 201), instrument

    def commande(self, corps):
        if set(corps) == {"personne", "droits"}:
            personne, droits = corps["personne"], corps["droits"]
            if (isinstance(personne, str) and personne in self.droits and isinstance(droits, list)
                    and all(d in ("creer", "modifier", "supprimer") for d in droits)):
                self.droits[personne] = droits
                return 204, None
        elif (corps.get("effet") in ("ralentir", "couper", "refuser", "fermer")
              and corps.get("methode") in ("GET", "POST", "PUT", "DELETE")
              and isinstance(corps.get("chemin"), str)):
            self.incidents.append(corps)
            return 204, None
        return 400, None


class Requete(BaseHTTPRequestHandler):
    def traiter(self):
        url = urlsplit(self.path)
        methode = self.command
        try:
            taille = int(self.headers.get("Content-Length", "0"))
            if not 0 <= taille <= 8192:
                raise ValueError
            corps = json.loads(self.rfile.read(taille)) if taille else {}
            if not isinstance(corps, dict):
                raise ValueError
        except ValueError:
            self.repondre(400, None)
            return

        serveur = self.server
        effet = None
        with serveur.verrou:
            if url.path == "/__luth":
                statut, valeur = {
                    "GET": lambda: (200, serveur.journal.copy()),
                    "POST": lambda: serveur.commande(corps),
                }.get(methode, lambda: (404, None))()
            elif url.path.startswith("/api/"):
                chemin = url.path.removeprefix("/api")
                query = parse_qs(url.query, keep_blank_values=True)
                parametres = {k: query[k] for k in ("nom", "page") if k in query}
                evenement = dict(methode=methode, chemin=chemin, query=parametres)
                if chemin == "/instruments" or chemin.startswith("/instruments/"):
                    evenement["corps"] = {k: corps[k] for k in ("nom", "famille") if isinstance(corps.get(k), str)}
                serveur.journal.append(evenement)
                for position, incident in enumerate(serveur.incidents):
                    if (incident["methode"] == methode and incident["chemin"] == chemin
                            and ("nom" not in incident or [incident["nom"]] == query.get("nom"))):
                        effet = serveur.incidents.pop(position)["effet"]
                        break
                autorisation = self.headers.get("Authorization", "")
                jeton = autorisation.removeprefix("Bearer ") if autorisation.startswith("Bearer ") else None
                statut, valeur = serveur.appel(methode, chemin, query, corps, jeton, effet)
            else:
                statut, valeur = 404, None
        if effet == "ralentir":
            sleep(1)
        if effet == "couper":
            self.connection.shutdown(socket.SHUT_RDWR)
            return
        self.repondre(statut, valeur)

    do_GET = do_POST = do_PUT = do_DELETE = traiter

    def repondre(self, statut, valeur):
        corps = b"" if valeur is None else json.dumps(valeur, ensure_ascii=False).encode()
        self.send_response(statut)
        if corps:
            media = "application/problem+json" if statut == 422 else "application/json"
            self.send_header("Content-Type", media)
        self.send_header("Content-Length", str(len(corps)))
        self.end_headers()
        try:
            self.wfile.write(corps)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, *_):
        pass


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8080)
    with Luth(parser.parse_args().port) as serveur:
        print(f"Luth : http://127.0.0.1:{serveur.server_port}/api", flush=True)
        serveur.serve_forever()
