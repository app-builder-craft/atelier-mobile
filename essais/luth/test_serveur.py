from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection, RemoteDisconnected
import json
from threading import Thread
from time import monotonic, sleep
import unittest

from serveur import Luth


class ServeurTest(unittest.TestCase):
    def setUp(self):
        self.serveur = Luth(0)
        thread = Thread(target=self.serveur.serve_forever)
        thread.start()
        self.addCleanup(self.serveur.server_close)
        self.addCleanup(thread.join)
        self.addCleanup(self.serveur.shutdown)

    def appel(self, methode, chemin, statut=200, corps=None, jeton=None):
        connexion = HTTPConnection("127.0.0.1", self.serveur.server_port, timeout=3)
        entetes = {"Content-Type": "application/json"}
        if jeton:
            entetes["Authorization"] = f"Bearer {jeton}"
        try:
            connexion.request(methode, chemin, json.dumps(corps) if corps is not None else None, entetes)
            reponse = connexion.getresponse()
            self.assertEqual(reponse.status, statut)
            brut = reponse.read()
            return json.loads(brut) if brut else None
        finally:
            connexion.close()

    def connecter(self, personne, statut=200, mot_de_passe="essai"):
        return self.appel("POST", "/api/connexion", statut,
                          {"identifiant": personne, "motDePasse": mot_de_passe})

    def incident(self, effet, methode, chemin, **conditions):
        self.appel("POST", "/__luth", 204, dict(effet=effet, methode=methode, chemin=chemin, **conditions))

    def test_session_et_droits(self):
        self.connecter("edition", 401, "secret-faux")
        self.appel("GET", "/api/instruments", 401)
        session = self.connecter("lecture")
        jeton = session["jeton"]
        self.assertEqual(session["menu"][0]["enfants"][0]["actions"], [])
        self.appel("POST", "/api/instruments", 403, {}, jeton)
        self.appel("PUT", "/api/instruments/i006", 403, {}, jeton)
        self.appel("DELETE", "/api/instruments/i006", 403, jeton=jeton)
        self.appel("POST", "/__luth", 204, {"personne": "lecture", "droits": ["modifier"]})
        profil = self.appel("GET", "/api/session", jeton=jeton)
        self.assertEqual(profil["menu"][0]["enfants"][0]["actions"], ["modifier"])
        self.appel("POST", "/api/instruments", 403, {}, jeton)
        self.appel("PUT", "/api/instruments/i006", corps={"nom": "Théorbe", "famille": "Cordes"}, jeton=jeton)
        self.appel("DELETE", "/api/session", 204, jeton=jeton)
        self.appel("GET", "/api/session", 401, jeton=jeton)
        journal = json.dumps(self.appel("GET", "/__luth"))
        for secret in (jeton, "secret-faux", "motDePasse"):
            self.assertNotIn(secret, journal)

    def test_recherche_et_fiche(self):
        jeton = self.connecter("lecture")["jeton"]
        tailles, suivantes = [], []
        for n in range(1, 4):
            page = self.appel("GET", f"/api/instruments?page={n}", jeton=jeton)
            tailles.append(len(page["instruments"]))
            suivantes.append(page["suivante"])
        self.assertEqual(tailles, [4, 4, 1])
        self.assertEqual(suivantes, [2, 3, None])
        page = self.appel("GET", "/api/instruments?nom=VIOLON", jeton=jeton)
        self.assertEqual([i["id"] for i in page["instruments"]], ["i008", "i009"])
        self.assertEqual(self.appel("GET", "/api/instruments?nom=vide", jeton=jeton),
                         {"instruments": [], "suivante": None})
        self.appel("GET", "/api/instruments?page=0", 400, jeton=jeton)
        self.assertEqual(self.appel("GET", "/api/instruments/i006", jeton=jeton)["nom"], "Luth")
        self.appel("GET", "/api/instruments/i000", 404, jeton=jeton)
        self.assertEqual(self.appel("GET", "/__luth")[-1]["chemin"], "/instruments/i000")

    def test_ecritures_refus_coupure(self):
        jeton = self.connecter("edition")["jeton"]
        saisie = {"nom": "Théorbe", "famille": "Cordes"}
        self.incident("refuser", "POST", "/instruments")
        refus = self.appel("POST", "/api/instruments", 422, saisie, jeton)
        self.assertEqual(refus["errors"][0]["field"], "nom")
        instrument = self.appel("POST", "/api/instruments", 201, saisie, jeton)
        self.assertEqual(instrument["id"], "i010")
        chemin = "/instruments/i010"
        self.assertEqual(self.appel("GET", "/api" + chemin, jeton=jeton), instrument)
        modifie = dict(saisie, nom="Viole")
        self.incident("refuser", "PUT", chemin)
        self.assertEqual(self.appel("PUT", "/api" + chemin, 422, modifie, jeton)["errors"][0]["field"], "nom")
        self.assertEqual(self.appel("GET", "/api" + chemin, jeton=jeton), instrument)
        self.incident("couper", "PUT", chemin)
        with self.assertRaises(RemoteDisconnected):
            self.appel("PUT", "/api" + chemin, corps=modifie, jeton=jeton)
        self.assertEqual(self.appel("GET", "/api" + chemin, jeton=jeton)["nom"], "Viole")
        self.assertEqual(self.appel("GET", "/__luth")[-2],
                         dict(methode="PUT", chemin=chemin, query={}, corps=modifie))
        self.appel("DELETE", "/api" + chemin, 204, jeton=jeton)
        self.appel("GET", "/api" + chemin, 404, jeton=jeton)

    def test_lecture_lente_et_expiration(self):
        jeton = self.connecter("edition")["jeton"]
        self.incident("ralentir", "GET", "/instruments", nom="Luth")
        with ThreadPoolExecutor() as pool:
            ancienne = pool.submit(self.appel, "GET", "/api/instruments?nom=Luth", jeton=jeton)
            limite = monotonic() + 0.8
            while self.appel("GET", "/__luth")[-1]["methode"] != "GET" and monotonic() < limite:
                sleep(0.01)
            recente = self.appel("GET", "/api/instruments?nom=Harpe", jeton=jeton)
            self.assertEqual(recente["instruments"][0]["nom"], "Harpe")
            self.assertFalse(ancienne.done())
            self.assertEqual(ancienne.result()["instruments"][0]["nom"], "Luth")
        self.incident("fermer", "GET", "/instruments")
        self.appel("GET", "/api/instruments", 401, jeton=jeton)
        self.appel("GET", "/api/session", 401, jeton=jeton)
        nouveau = self.connecter("edition")["jeton"]
        self.appel("GET", "/api/instruments", jeton=nouveau)
