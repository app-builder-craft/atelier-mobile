"""Parcours bilingue de l’APK témoin sur un AVD isolé."""
from argparse import ArgumentParser
from http.server import ThreadingHTTPServer
import json
import os
from pathlib import Path
import platform
import tempfile
import threading
from urllib.parse import unquote, urlsplit

from telephone import (
    Etat, JETON, Pages, PAQUET, MEDIA, attendre, bouton, clic, colonne, demarrer, entrer_dans,
    evenement, image_ecran, page, texte, trouver, voir,
)


class Bilingue(Pages):
    def traiter(self):
        etat = self.server.etat
        langue, = self.headers.get_all("Accept-Language") or ()
        assert langue in {"fr", "en"}, langue
        chemin = unquote(urlsplit(self.path).path)
        etat.appels.append((self.command, chemin, langue, self.headers.get("If-None-Match")))
        assert self.headers.get("User-Agent") == f"{PAQUET}/1"
        connexion = (self.command, chemin) == ("POST", "/connexion")
        if not connexion:
            assert self.headers.get("Authorization") == f"Bearer {JETON}"
        if connexion or (chemin == "/session" and self.command == "GET"):
            if not connexion and self.headers.get("If-None-Match") == '"fixe"':
                return self.repondre(304, ETag='"fixe"')
            projection = etat.session()
            if connexion:
                assert json.loads(self.lire()) == dict(identifiant="Mina", motDePasse="fictif")
                etat.connecte = True
            else:
                projection.pop("jeton")
            if langue == "en":
                for item in projection["menu"]:
                    item["titre"] = {"/contact": "Open contact", "/catalogue": "Native choice"}[item["chemin"]]
            return self.repondre(200, projection, ETag='"fixe"')

        if chemin == "/pages/contact" and self.command == "GET":
            if langue == "en":
                assert etat.page_anglaise.wait(25), "Lecture anglaise non libérée"
            nom, titre, envoyer = (
                ("Full name", "Contact form", "Send") if langue == "en"
                else ("Nom entier", "Formulaire de contact", "Envoyer")
            )
            return self.repondre(200, page("contact", [
                colonne("titre", "champ", "image", "envoi"),
                texte("titre", titre),
                dict(id="champ", component="TextField", label=nom, value={"path": "/nom"}),
                dict(id="image", component="Image", url="/pages/images/petite.png",
                     description="Lanterne", variant="icon"),
                *bouton("envoi", envoyer, evenement("contact.enregistrer", nom="/nom")),
            ], {"nom": ""}), MEDIA)
        if chemin == "/pages/contact/actions" and not etat.coupure:
            etat.refus_geste = (422, "Name too short" if langue == "en" else "Nom trop court")
        return super().traiter()

    do_GET = do_POST = do_DELETE = traiter


def preparer(projet):
    temoin = Path(__file__).with_name("Temoin.kt").read_text()
    temoin = temoin.replace(
        "import androidx.compose.ui.Modifier",
        "import androidx.compose.ui.res.stringResource\n"
        "import androidx.compose.ui.Modifier",
    )
    temoin = temoin.replace(
        "    val session by service.session.collectAsState()",
        """    val session by service.session.collectAsState()
    val actualisation by service.actualisationLangue.collectAsState()
    val locale = java.util.Locale.forLanguageTag(stringResource(R.string.langue_affichee))""",
    ).replace(
        "            val menu = session?.menu",
        """            Text(stringResource(R.string.accueil))
            val date = java.time.LocalDate.of(2027, 1, 15)
            Text(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", locale).format(date))
            Text(java.text.NumberFormat.getNumberInstance(locale).format(1234.5))
            val menu = session?.menu""",
    ).replace(
        "                menu == null -> Button",
        """                actualisation && destination == null -> Text(stringResource(R.string.accueil))

                menu == null && !actualisation -> Button""",
    ).replace("MenuLanterne(menu, ::ouvrir)", "MenuLanterne(menu.orEmpty(), ::ouvrir)")
    cible = projet / "interface/src/main/java/atelier/mobile/interfaceui/ActivitePrincipale.kt"
    cible.write_text(temoin)


def regler(app, langue):
    choix = ("--locales", langue) if langue else ()
    resultat = app.shell("cmd", "locale", "set-app-locales", PAQUET, "--user", "0", *choix)
    assert "Error" not in resultat, resultat


def jouer(app, etat, apk, preuves):
    app.adb("install", str(apk), delai=60)
    app.shell("am", "start", "-W", "-n",
              f"{PAQUET}/atelier.mobile.interfaceui.ActivitePrincipale", delai=75)
    voir(app, "Temporary identity")
    voir(app, "15 January 2027")
    voir(app, "1,234.5")
    regler(app, "fr")
    voir(app, "Identité provisoire")
    voir(app, "15 janvier 2027")
    voir(app, "1\u202f234,5")
    clic(app, "Entrer")
    clic(app, "Ouvrir contact")
    voir(app, "Formulaire de contact")
    entrer_dans(app, "Nom entier")
    app.shell("input", "text", "Mi", delai=60)
    app.shell("input", "keyevent", "KEYCODE_BACK", delai=35)
    clic(app, "Envoyer")
    voir(app, "Nom trop court")
    saisie = voir(app, "Mi", False).get("text")
    (preuves / "francais.png").write_bytes(image_ecran(app))

    app.shell("am", "start", "-a", "android.settings.APP_LOCALE_SETTINGS", "-d", f"package:{PAQUET}", delai=60)
    clic(app, "English")
    clic(app, "United Kingdom")
    attendre(
        lambda: "[en-GB]" in app.shell("cmd", "locale", "get-app-locales", PAQUET),
        "langue appliquée par les réglages",
    )
    app.shell("am", "start", "-W", "--activity-reorder-to-front", "-n",
              f"{PAQUET}/atelier.mobile.interfaceui.ActivitePrincipale", delai=75)
    voir(app, "Temporary identity")
    attendre(lambda: ("GET", "/pages/contact", "en", None) in etat.appels, "page anglaise demandée")
    try:
        affiches = {noeud.get("text") for noeud in app.ecran()}
        assert "Temporary identity" in affiches
        assert "Formulaire de contact" not in affiches and "Nom trop court" not in affiches
    finally:
        etat.page_anglaise.set()
    voir(app, "Contact form")
    voir(app, saisie)
    clic(app, "Send")
    voir(app, "Name too short")
    (preuves / "anglais.png").write_bytes(image_ecran(app))
    app.shell("input", "keyevent", "KEYCODE_BACK", delai=35)
    clic(app, "Open contact")
    voir(app, "Contact form")
    etat.page_anglaise.clear()
    etat.coupure = True
    clic(app, "Send")
    voir(app, "Aucune réponse à ton envoi", False)
    etat.droit = False
    route = f"tcp:{etat.port}"
    app.adb("reverse", "--remove", route)
    regler(app, "fr")
    voir(app, "Identité provisoire")
    voir(app, "Aucune réponse à ton envoi", False)
    assert trouver(app, "Contact form") is None
    app.adb("reverse", route, route)
    etat.page_anglaise.set()
    app.shell("svc", "wifi", "disable")
    app.shell("svc", "wifi", "enable")
    voir(app, "Cette page est indisponible.")
    assert trouver(app, "Formulaire de contact") is None
    clic(app, "Quitter")
    voir(app, "Entrer")
    attendus = {
        ("POST", "/connexion"), ("GET", "/session"), ("GET", "/signal"),
        ("GET", "/pages/contact"), ("POST", "/pages/contact/actions"),
        ("GET", "/pages/images/petite.png"), ("DELETE", "/session"),
    }
    attendre(lambda: attendus <= {(m, p) for m, p, _, _ in etat.appels}, "les sept appels")
    assert len(etat.gestes) == 3, etat.gestes
    assert ("GET", "/session", "en", None) in etat.appels
    assert ("GET", "/session", "fr", None) in etat.appels
    print(etat.appels, flush=True)


def allemand(app, etat):
    regler(app, "")
    redemarrage = app.adb("root")
    assert "cannot run as root" not in redemarrage, redemarrage
    app.adb("wait-for-device", delai=30)
    app.shell("setprop", "persist.sys.locale", "de-DE")
    app.adb("reboot")
    app.adb("wait-for-device", delai=80)
    attendre(
        lambda: app.shell("getprop", "sys.boot_completed", check=False) == "1",
        "redémarrage en allemand", 100,
    )
    assert app.shell("getprop", "persist.sys.locale") == "de-DE"
    attendre(
        lambda: app.shell("pm", "path", PAQUET, check=False).startswith("package:"),
        "application disponible après le redémarrage", 65,
    )
    app.shell("wm", "dismiss-keyguard")
    route = f"tcp:{etat.port}"
    app.adb("reverse", route, route)
    app.shell("am", "start", "-W", "-n",
              f"{PAQUET}/atelier.mobile.interfaceui.ActivitePrincipale", delai=75)
    voir(app, "Identité provisoire")
    avant = len(etat.appels)
    clic(app, "Entrer")
    attendre(lambda: ("POST", "/connexion", "fr", None) in etat.appels[avant:], "repli français")
    print("Système de-DE, texte affiché et en-tête français", flush=True)


def main():
    cli = ArgumentParser(description=__doc__)
    cli.add_argument("apk", type=Path)
    cli.add_argument("preuves", type=Path)
    cli.add_argument("--port", type=int, required=True)
    cli.add_argument("--allemand", action="store_true")
    args = cli.parse_args()
    sdk = Path(os.environ["ANDROID_HOME"])
    abi = "arm64-v8a" if platform.machine() == "arm64" else "x86_64"
    image = sdk / f"system-images/android-36/google_apis/{abi}"
    etat = Etat()
    etat.appels = []
    etat.page_anglaise = threading.Event()
    with ThreadingHTTPServer(("127.0.0.1", args.port), Bilingue) as serveur:
        serveur.etat = etat
        etat.port = serveur.server_port
        fil = threading.Thread(target=serveur.serve_forever, daemon=True)
        fil.start()
        try:
            with tempfile.TemporaryDirectory(prefix="langues-avd-") as dossier:
                with demarrer(Path(dossier), sdk, image, None, args.preuves) as app:
                    route = f"tcp:{etat.port}"
                    app.adb("reverse", route, route)
                    jouer(app, etat, args.apk, args.preuves)
                    if args.allemand:
                        allemand(app, etat)
        finally:
            etat.page_anglaise.set()
            etat.sortie.set()
            serveur.shutdown()
            fil.join(timeout=5)


if __name__ == "__main__":
    main()
