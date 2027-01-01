"""Vérifie la publication d’une page et d’un geste après l’installation d’un seul APK."""
from argparse import ArgumentParser
from contextlib import contextmanager
import gzip
from hashlib import sha256
from http.server import ThreadingHTTPServer
import json
import os
from pathlib import Path
import platform
import shutil
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import threading

ESSAI = Path(__file__).resolve().parent
sys.path.insert(0, str(ESSAI.parent / "android"))
from appareil import attendre, demarrer
from service import Requete

PAQUET = "example.lanterne.mobile"
MEDIA = "application/a2ui+json"
CATALOGUE = "https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"
JETON = "lanterne-fictive"


def page(surface, composants, donnees=None):
    messages = [{"version": "v0.9", "createSurface": {"surfaceId": surface, "catalogId": CATALOGUE}}]
    if donnees is not None:
        messages.append({"version": "v0.9", "updateDataModel": {
            "surfaceId": surface, "path": "/", "value": donnees}})
    messages.append({"version": "v0.9", "updateComponents": {
        "surfaceId": surface, "components": composants}})
    return messages


def texte(identifiant, valeur):
    return dict(id=identifiant, component="Text", text=valeur)


def colonne(*enfants):
    return dict(id="root", component="Column", children=list(enfants))


def bouton(identifiant, valeur, action):
    etiquette = "titre_" + identifiant
    return [dict(id=identifiant, component="Button", child=etiquette, action=action), texte(etiquette, valeur)]


def evenement(nom_geste, **liaisons):
    return {"event": {"name": nom_geste, "context": {cle: {"path": val} for cle, val in liaisons.items()}}}


def lien(url):
    return {"functionCall": {"call": "openUrl", "args": {"url": url}}}


class Etat:
    def __init__(self):
        self.nom = ""
        self.titre = "Formulaire initial"
        self.nouveau = False
        self.droit = True
        self.coupure = False
        self.limite = None
        self.titre_ardoise = ""
        self.lecture = []
        self.gestes = []
        self.sessions = []
        self.signaux = threading.Condition()
        self.revision = 0
        self.connecte = False
        self.ecoute = threading.Event()
        self.sortie = threading.Event()

    def relis(self):
        attendre(self.ecoute.is_set, "le service est écouté")
        with self.signaux:
            self.revision += 1
            self.signaux.notify_all()

    def session(self):
        def item(chemin, titre, enfants=()):
            return dict(chemin=chemin, titre=titre, actions=[], enfants=list(enfants))
        menu = [item("/catalogue", "Choix natif")]
        if self.droit:
            menu += [item("/contact", "Ouvrir contact")]
        if self.nouveau:
            enfant = dict(chemin="/atelier/ardoise", titre="Nouvelle ardoise", actions=[])
            menu += [item("/atelier", "Atelier", [enfant])]
        chemins = [n["chemin"] for n in menu]
        chemins += [f["chemin"] for n in menu for f in n["enfants"]]
        return dict(jeton=JETON, personne=dict(nom="Mina"), chemins=chemins, menu=menu)

    def document(self, chemin):
        if chemin == "atelier/ardoise":
            return page("ardoise", [
                colonne("titre", "depot"), texte("titre", self.titre_ardoise),
                *bouton("depot", "Deposer une luciole", evenement("ardoise.depot.v2")),
            ])
        if chemin == "atelier":
            return page("atelier", [texte("root", "Visite")])
        champs = [
            dict(id="champ", component="TextField", label="Nom entier", value={"path": "/nom"}),
            dict(id="temoin", component="TextField", label="Autre champ", value={"path": "/autre"}),
            *bouton("envoi", "Envoyer", evenement("contact.enregistrer", nom="/nom")),
            *bouton("interdit", "Lien refuse", lien("/inconnue")),
        ]
        suite = ["titre", "champ", "temoin", "envoi", "interdit"]
        if self.nouveau:
            champs += bouton("suite", "Visiter ardoise", lien("/atelier/ardoise"))
            suite += ["suite"]
        return page("contact", [colonne(*suite), texte("titre", self.titre), *champs],
                    dict(nom=self.nom, autre=""))


class Pages(Requete):
    def traiter(self):
        etat = self.server.etat
        methode = self.command
        from urllib.parse import unquote, urlsplit
        chemin = unquote(urlsplit(self.path).path)
        assert self.headers["User-Agent"] == f"{PAQUET}/1", self.headers
        if (methode, chemin) == ("POST", "/connexion"):
            assert json.loads(self.lire()) == dict(identifiant="Mina", motDePasse="fictif")
            etat.connecte = True
            return self.repondre(200, etat.session())
        assert self.headers.get("Authorization") == f"Bearer {JETON}"
        if chemin == "/session":
            etat.sessions.append(methode)
            if methode == "DELETE":
                etat.connecte = False
                return self.repondre(204)
            profil = etat.session()
            del profil["jeton"]
            return self.repondre(200, profil)
        if chemin == "/signal":
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Connection", "close")
            self.end_headers()
            with etat.signaux:
                precedente = etat.revision
                etat.ecoute.set()
            while not etat.sortie.is_set():
                with etat.signaux:
                    etat.signaux.wait_for(lambda: etat.sortie.is_set() or precedente != etat.revision, 5)
                    relire = precedente != etat.revision
                    precedente = etat.revision
                try:
                    self.wfile.write(b"event: relis\ndata: 1\n\n" if relire else b": battement\n\n")
                    self.wfile.flush()
                except OSError:
                    break
            self.close_connection = True
            return

        assert self.headers["Accept"] == f"{MEDIA}, application/problem+json"
        assert chemin.startswith("/pages/"), chemin
        cible = chemin.removeprefix("/pages/").removesuffix("/actions")
        if f"/{cible}" not in etat.session()["chemins"]:
            return self.repondre(403, {}, "application/problem+json")
        if methode == "GET":
            etat.lecture.append(cible)
            doc = etat.document(cible)
            if etat.limite is not None:
                # Taille annoncée du flux compressé, ou aucun Content-Length décompressé.
                corps = json.dumps(doc).encode()
                corps += b" " * (etat.limite - len(corps))
                print(f"Réponse gzip pour {cible} : {len(corps)} octets décompressés", flush=True)
                corps = gzip.compress(corps)
                return self.repondre(200, corps, MEDIA, Content_Encoding="gzip")
            return self.repondre(200, doc, MEDIA)
        assert self.headers["Content-Type"].split(";")[0] == MEDIA and chemin.endswith("/actions")
        message = json.loads(self.lire())
        assert message["version"] == "v0.9"
        action = message["action"]
        assert set(action) == {"name", "surfaceId", "sourceComponentId", "timestamp", "context"}
        assert action["timestamp"].endswith("Z")
        etat.gestes.append(action)
        if etat.coupure:
            self.close_connection = True
            self.connection.shutdown(socket.SHUT_RDWR)
            return
        if action["name"] == "ardoise.depot.v2":
            assert cible == "atelier/ardoise" and action["context"] == {}
            etat.titre_ardoise = "Luciole deposee"
            return self.repondre(200, etat.document(cible), MEDIA)
        assert cible == "contact" and action["name"] == "contact.enregistrer"
        nom = action["context"]["nom"]
        if len(nom) < 4:
            return self.repondre(422, {"errors": [
                {"pointer": "/action/context/nom", "message": "Nom trop court"},
                {"pointer": "/hors-page", "message": "Ne pas montrer"},
            ]}, "application/problem+json")
        etat.nom = nom
        etat.titre = "Nom enregistre"
        return self.repondre(200, etat.document(cible), MEDIA)

    do_GET = do_POST = do_DELETE = traiter


@contextmanager
def servir(etat, port):
    with ThreadingHTTPServer(("127.0.0.1", port), Pages) as serveur:
        serveur.etat = etat
        fil = threading.Thread(target=serveur.serve_forever, daemon=True)
        fil.start()
        try:
            yield serveur.server_port
        finally:
            etat.sortie.set()
            with etat.signaux:
                etat.signaux.notify_all()
            serveur.shutdown()
            fil.join(timeout=5)


def trouver(app, texte, exact=True):
    return next((n for n in app.ecran()
                 if (n.get("text") == texte if exact else texte in n.get("text", ""))), None)


def voir(app, texte, exact=True):
    def chercher():
        cible = trouver(app, texte, exact)
        return (cible,) if cible is not None else None
    return app.piloter(chercher, texte)[0]


def clic(app, texte, exact=True):
    cible = voir(app, texte, exact)
    app.toucher(cible)


def entrer_dans(app, champ):
    # Une personne écrit quand le clavier est là. ADB, lui, écrit tout de suite :
    # sur un poste chargé, la première lettre partait pendant l’ouverture du clavier.
    clic(app, champ, False)

    def pret():
        saisie = any(n.get("class") == "android.widget.EditText" and n.get("focused") == "true"
                     for n in app.ecran())
        return saisie and "mInputShown=true" in app.shell("dumpsys", "input_method", check=False)
    app.piloter(pret, f"clavier ouvert sur {champ}")


def image_ecran(app):
    return subprocess.run(app.commande + app.cible + ["exec-out", "screencap", "-p"],
                          env=app.env, timeout=10, check=True, capture_output=True).stdout


def paysage(app):
    largeur, hauteur = struct.unpack(">II", image_ecran(app)[16:24])
    return largeur > hauteur


def capture(app, dossier, nom):
    if not dossier:
        return
    (dossier / f"{nom}.png").write_bytes(image_ecran(app))
    (dossier / f"{nom}.xml").write_text(app.shell("cat", "/data/local/tmp/m3b-fenetre.xml"))


def jouer(app, etat, apk, dossier):
    empreinte = sha256(apk.read_bytes()).hexdigest()
    print(f"APK installé une fois {empreinte}", flush=True)
    app.adb("install", str(apk), delai=60)
    chemin_installe = app.shell("pm", "path", PAQUET).removeprefix("package:")
    assert app.shell("sha256sum", chemin_installe).split()[0] == empreinte
    lancement = app.shell(
        "am", "start", "-W", "-n", f"{PAQUET}/atelier.mobile.interfaceui.ActivitePrincipale", delai=45,
    )
    assert "Error" not in lancement, lancement
    clic(app, "Entrer")
    clic(app, "Choix natif")
    voir(app, "Ecran natif")
    assert etat.lecture == []
    app.shell("input", "keyevent", "KEYCODE_BACK")

    # Le menu et la description changent après l’installation du seul APK.
    voir(app, "Ouvrir contact")
    assert trouver(app, "Nouvelle ardoise") is None
    etat.nouveau = True
    etat.titre_ardoise = "Ardoise publiee apres installation"
    etat.relis()
    clic(app, "Nouvelle ardoise")
    voir(app, "Ardoise publiee apres installation")
    clic(app, "Deposer une luciole")
    voir(app, "Luciole deposee")
    assert etat.gestes[-1]["name"] == "ardoise.depot.v2"
    assert sha256(apk.read_bytes()).hexdigest() == empreinte
    assert app.shell("sha256sum", chemin_installe).split()[0] == empreinte
    capture(app, dossier, "nouvelle-page-nouveau-geste")
    print("Même APK : nouvelle page imbriquée, action ardoise.depot.v2 reçue, Luciole deposee affiché", flush=True)
    app.shell("input", "keyevent", "KEYCODE_BACK")

    etat.limite = 128 * 1024 + 1
    clic(app, "Ouvrir contact")
    attendre(lambda: etat.lecture.count("contact") == 1, "limite de corps")
    voir(app, "Ouvrir contact")
    assert trouver(app, "Formulaire initial") is None
    etat.limite -= 1
    clic(app, "Ouvrir contact")
    attendre(lambda: etat.lecture.count("contact") >= 2, "lecture du corps à la limite")
    voir(app, "Formulaire initial")
    etat.limite = None
    capture(app, dossier, "clair")
    print("Natif prioritaire et gzip à 128 Kio accepté, +1 rejeté", flush=True)

    clic(app, "Lien refuse")
    voir(app, "Formulaire initial")
    assert "inconnue" not in etat.lecture
    entrer_dans(app, "Nom entier")
    app.shell("input", "text", "Mi")
    voir(app, "Mi")
    app.shell("input", "keyevent", "KEYCODE_BACK")
    clic(app, "Envoyer")
    voir(app, "Nom trop court", False)
    assert trouver(app, "Ne pas montrer", False) is None
    assert etat.gestes[-1]["context"] == {"nom": "Mi"}
    capture(app, dossier, "refus")

    etat.titre = "Formulaire relu"
    etat.relis()
    voir(app, "Formulaire relu")
    voir(app, "Mi", False)
    app.shell("cmd", "uimode", "night", "yes")
    app.shell("settings", "put", "system", "font_scale", "2.0")
    voir(app, "Formulaire relu")
    assert app.shell("settings", "get", "system", "font_scale") == "2.0"
    capture(app, dossier, "sombre-200")
    app.shell("settings", "put", "system", "font_scale", "1.0")
    app.shell("settings", "put", "system", "accelerometer_rotation", "0")
    app.shell("settings", "put", "system", "user_rotation", "1")
    attendre(lambda: paysage(app), "rotation en paysage")
    voir(app, "Mi", False)
    capture(app, dossier, "rotation")
    app.shell("settings", "put", "system", "user_rotation", "0")
    attendre(lambda: not paysage(app), "retour en portrait")
    print("Refus ciblé, brouillon après signal et rotation", flush=True)

    entrer_dans(app, "Nom entier")
    app.shell("input", "keyevent", "KEYCODE_MOVE_END")
    app.shell("input", "text", "na")
    voir(app, "Mina")
    app.shell("input", "keyevent", "KEYCODE_BACK")
    etat.coupure = True
    attendues = len(etat.lecture)
    clic(app, "Envoyer")
    attendre(lambda: len(etat.lecture) > attendues, "relecture après écriture interrompue")
    assert [g["context"] for g in etat.gestes if g["name"] == "contact.enregistrer"] == [
        {"nom": "Mi"}, {"nom": "Mina"},
    ]
    etat.coupure = False
    voir(app, "Mina", False)
    clic(app, "Envoyer")
    voir(app, "Nom enregistre")
    print("Écriture interrompue envoyée une fois, puis lecture et nouvelle tentative", flush=True)

    clic(app, "Visiter ardoise")
    voir(app, "Luciole deposee")
    app.shell("input", "keyevent", "KEYCODE_BACK")
    voir(app, "Nom enregistre")
    etat.droit = False
    etat.relis()
    voir(app, "Nouvelle ardoise")
    assert trouver(app, "Nom enregistre") is None
    clic(app, "Quitter")
    voir(app, "Entrer")
    attendre(lambda: "DELETE" in etat.sessions, "déconnexion")
    print("Retour, droit retiré pendant l’affichage et déconnexion vérifiés", flush=True)


def main():
    options = ArgumentParser(description=__doc__)
    options.add_argument("--api", default="36")
    options.add_argument("--diagnostics", type=Path)
    options.add_argument("--apk", type=Path)
    options.add_argument("--port", type=int, default=0)
    args = options.parse_args()
    if args.apk and not args.port:
        options.error("--apk nécessite le --port fourni à Gradle")
    sdk = Path(os.environ["ANDROID_HOME"])
    abi = "arm64-v8a" if platform.machine() in {"arm64", "aarch64"} else "x86_64"
    image = sdk / f"system-images/android-{args.api}/google_apis/{abi}"
    if not (image / "source.properties").is_file():
        raise SystemExit(f"Image API {args.api} absente : {image}")
    dossier = args.diagnostics
    if dossier:
        dossier.mkdir(parents=True, exist_ok=True)
    etat = Etat()
    with tempfile.TemporaryDirectory(prefix="pages-a2ui-") as temporaire, servir(etat, args.port) as port:
        travail = Path(temporaire)
        apk = args.apk
        if apk is None:
            projet = travail / "application"
            subprocess.run([ESSAI / "preparer", projet], check=True, timeout=30)
            cible = projet / "interface/src/main/java/atelier/mobile/interfaceui/ActivitePrincipale.kt"
            shutil.copy(ESSAI / "Temoin.kt", cible)
            subprocess.run([
                "./gradlew", ":interface:assembleDebug", "--no-daemon", "--console=plain",
                f"-PadresseLocale.lanterne=http://127.0.0.1:{port}",
            ], cwd=projet, check=True, timeout=420)
            apk = projet / "interface/build/outputs/apk/debug/interface-debug.apk"
        with demarrer(travail, sdk, image, None, dossier) as app:
            app.adb("reverse", "--no-rebind", f"tcp:{port}", f"tcp:{port}")
            jouer(app, etat, apk, dossier)


def interrompre(_signal, _cadre):
    raise KeyboardInterrupt


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrompre)
    main()
