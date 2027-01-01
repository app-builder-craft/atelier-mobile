"""Parcours bilingue de l’APK témoin sur un AVD isolé."""
from argparse import ArgumentParser
from hashlib import sha256
from http.server import ThreadingHTTPServer
import json
import os
from pathlib import Path
import platform
import re
import shutil
import signal
import subprocess
import tempfile
import threading
import time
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
            if langue == "en" and not etat.page_anglaise.wait(45):
                return self.repondre(503)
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
    essais = Path(__file__).resolve().parent
    interface = projet / "interface"
    gradle = interface / "build.gradle.kts"
    gradle.write_text(gradle.read_text().replace(
        "    implementation(libs.activity.compose)", "    implementation(libs.activity.compose)\n"
        "    implementation(libs.appcompat)",
    ))
    themes = interface / "src/main/res/values/themes.xml"
    themes.write_text(themes.read_text().replace(
        "android:style/Theme.Material.Light.NoActionBar", "Theme.AppCompat.Light.NoActionBar",
    ))
    manifeste = interface / "src/main/AndroidManifest.xml"
    manifeste.write_text(manifeste.read_text().replace("        <activity", """        <service
            android:name="androidx.appcompat.app.AppLocalesMetadataHolderService"
            android:enabled="false"
            android:exported="false">
            <meta-data android:name="autoStoreLocales" android:value="true" />
        </service>

        <activity""", 1))
    temoin = (essais / "Temoin.kt").read_text().replace(
        "androidx.activity.ComponentActivity", "androidx.appcompat.app.AppCompatActivity",
    ).replace(": ComponentActivity()", ": AppCompatActivity()")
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
        """            selecteurLangue()
            Text(stringResource(R.string.accueil))
            val date = java.time.LocalDate.of(2027, 1, 15)
            Text(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", locale).format(date))
            Text(java.text.NumberFormat.getNumberInstance(locale).format(1234.5))
            val menu = session?.menu""",
    ).replace(
        "                menu == null -> Button",
        """                actualisation && destination == null -> Text(stringResource(R.string.accueil))

                menu == null && !actualisation -> Button""",
    ).replace("MenuLanterne(menu, ::ouvrir)", "MenuLanterne(menu.orEmpty(), ::ouvrir)")
    cible = interface / "src/main/java/atelier/mobile/interfaceui"
    (cible / "ActivitePrincipale.kt").write_text(temoin)
    shutil.copyfile(essais / "SelecteurLangue.kt", cible / "SelecteurLangue.kt")


def locale_android(app, balise):
    attendre(lambda: f"[{balise}]" in app.shell("cmd", "locale", "get-app-locales", PAQUET),
             f"langue Android {balise}")


def choisir(app, langue, selection):
    clic(app, "Langue :", False)
    voir(app, "Langue de l’application")
    noeuds = app.ecran()
    parents = {enfant: parent for parent in noeuds for enfant in parent}
    radios = [n for n in noeuds if n.get("class") == "android.widget.RadioButton"]
    options = {}
    for radio in radios:
        # Compose peut exposer le rôle comme enfant virtuel de la ligne accessible.
        if radio.get("checkable") != "true":
            radio = parents[radio]
        assert radio.get("checkable") == "true" and radio.get("focusable") == "true", radio.attrib
        libelle = radio.get("text") or radio.get("content-desc")
        if not libelle:
            libelle = " ".join(n.get("text") for n in radio.iter("node") if n.get("text"))
        options[libelle.strip()] = radio
    assert set(options) == {"français", "English", "Comme le téléphone"}, [n.attrib for n in options.values()]
    coches = [libelle for libelle, n in options.items() if "true" in (n.get("selected"), n.get("checked"))]
    assert coches == [selection], [n.attrib for n in options.values()]
    app.toucher(options[langue])


def ouvrir(app, *options, attendre_demarrage=True):
    attente = ("-W",) if attendre_demarrage else ()
    app.shell("am", "start", *attente, "--activity-reorder-to-front", "-n",
              f"{PAQUET}/atelier.mobile.interfaceui.ActivitePrincipale", *options, delai=75)


def jouer(app, etat, apk, preuves, api):
    app.adb("install", str(apk), delai=60)
    ouvrir(app)
    voir(app, "Temporary identity")
    voir(app, "15 January 2027")
    voir(app, "1,234.5")
    choisir(app, "français", "Comme le téléphone")
    if api >= 33:
        locale_android(app, "fr")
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

    if api >= 33:
        app.shell("am", "start", "-a", "android.settings.APP_LOCALE_SETTINGS", "-d", f"package:{PAQUET}", delai=60)
        clic(app, "English")
        clic(app, "United Kingdom")
        locale_android(app, "en-GB")
        ouvrir(app, attendre_demarrage=False)
    else:
        choisir(app, "English", "français")
    attendre(lambda: ("GET", "/pages/contact", "en", None) in etat.appels, "page anglaise demandée")
    try:
        voir(app, "Temporary identity")
        affiches = {noeud.get("text") for noeud in app.ecran()}
        assert "Formulaire de contact" not in affiches and "Nom trop court" not in affiches
    finally:
        etat.page_anglaise.set()

    def resultat_page():
        affiches = {noeud.get("text") for noeud in app.ecran()}
        assert "Formulaire de contact" not in affiches and "Nom trop court" not in affiches
        return next((texte for texte in affiches if texte in {
            "Contact form", "Pas de connexion. La page ne peut pas encore s’ouvrir.",
        }), None)

    # Si l’AVD a dépassé les quinze secondes du moteur pendant le relevé, le
    # retour du réseau doit provoquer la même relecture dans la langue choisie.
    if attendre(resultat_page, "résultat de la page anglaise", 45) != "Contact form":
        app.shell("svc", "wifi", "disable")
        app.shell("svc", "wifi", "enable")
    voir(app, "Contact form")
    voir(app, saisie)
    clic(app, "Send")
    voir(app, "Name too short")
    (preuves / "anglais.png").write_bytes(image_ecran(app))
    if "mInputShown=true" in app.shell("dumpsys", "input_method", check=False):
        app.shell("input", "keyevent", "KEYCODE_BACK", delai=35)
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
    choisir(app, "français", "English")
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
    choisir(app, "English", "français")
    if api >= 33:
        locale_android(app, "en")
    voir(app, "Temporary identity")
    app.shell("am", "force-stop", PAQUET)
    ouvrir(app)
    voir(app, "Temporary identity")
    choisir(app, "Comme le téléphone", "English")
    if api >= 33:
        locale_android(app, "")
    voir(app, "Langue : Comme le téléphone")
    print("Langue retrouvée après fermeture, choix système rétabli", flush=True)


def allemand(app, etat):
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
    app.shell("input", "keyevent", "KEYCODE_HOME")
    attendre(
        lambda: any("launcher" in n.get("package", "") for n in app.ecran()),
        "lanceur disponible après le redémarrage", 65,
    )
    route = f"tcp:{etat.port}"
    app.adb("reverse", route, route)
    ouvrir(app)
    voir(app, "Identité provisoire")
    avant = len(etat.appels)
    clic(app, "Entrer")
    attendre(lambda: ("POST", "/connexion", "fr", None) in etat.appels[avant:], "repli français")
    print("Système de-DE, texte affiché et en-tête français", flush=True)


def verifier_talkback(app, apk, preuves):
    paquet = "com.android.talkback"
    service = paquet + "/com.google.android.marvin.talkback.TalkBackService"
    app.adb("install", str(apk), delai=60)
    app.adb("root")
    app.adb("wait-for-device", delai=35)
    dossier = f"/data/user_de/0/{paquet}"
    proprietaire = app.shell("stat", "-c", "%u:%g", dossier)
    with tempfile.NamedTemporaryFile() as preferences:
        # L’APK de référence ouvre sinon son écran de nouveautés au premier démarrage.
        preferences.write(b"""<map>
    <int name="app_version" value="370044210" />
    <boolean name="first_time_user" value="false" />
    <boolean name="has_training_exit" value="true" />
    <boolean name="has_onboarding_exit" value="true" />
    <boolean name="pref_update_multi_finger_gestures_shown_key" value="true" />
    <boolean name="pref_update_talkback91_shown_key" value="true" />
    <boolean name="pref_tts_overlay" value="true" />
    <string name="pref_log_level">2</string>
</map>""")
        preferences.flush()
        app.adb("push", preferences.name, "/data/local/tmp/talkback-preferences.xml")
    app.shell("mkdir", "-p", f"{dossier}/shared_prefs")
    app.shell("cp", "/data/local/tmp/talkback-preferences.xml", f"{dossier}/shared_prefs/{paquet}_preferences.xml")
    app.shell("chown", "-R", proprietaire, f"{dossier}/shared_prefs")
    app.shell("restorecon", "-R", f"{dossier}/shared_prefs")
    choisir(app, "English", "Comme le téléphone")
    voir(app, "Temporary identity")
    anglais = voir(app, "Langue : English")
    app.shell("settings", "put", "secure", "enabled_accessibility_services", service)
    app.shell("settings", "put", "secure", "accessibility_enabled", "1")
    try:
        attendre(lambda: app.shell("settings", "get", "secure", "touch_exploration_enabled") == "1",
                 "exploration tactile TalkBack active")
        ouvrir(app)

        def annonces():
            lignes = app.adb("logcat", "-d", "-s", "SpeechControllerImpl:V").splitlines()
            return [ligne for ligne in lignes if "Speaking fragment" in ligne]

        premiere = attendre(annonces, "synthèse TalkBack prête", 25)
        annonce = next((ligne for ligne in premiere if "English" in ligne), None)
        if not annonce:
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", anglais.attrib["bounds"]))
            x, y = (x1 + x2) // 2, (y1 + y2) // 2
            # Un déplacement dans le bouton explore son libellé sans l’activer.
            app.shell("input", "touchscreen", "swipe", str(x - 10), str(y), str(x + 10), str(y), "700")
            annonce = attendre(lambda: next((l for l in annonces() if "English" in l), None),
                               "Annonce TalkBack de l’option English", 25)
        (preuves / "talkback.txt").write_text(annonce + "\n")
        print(annonce, flush=True)
    except AssertionError:
        (preuves / "talkback-services.log").write_text(app.shell("dumpsys", "accessibility"))
        (preuves / "talkback-tts.log").write_text(app.adb(
            "logcat", "-d", "-s", "TalkBackService:V", "SpeechControllerImpl:V", "FailoverTextToSpeech:V", "AndroidRuntime:E",
        ))
        raise
    finally:
        app.shell("settings", "delete", "secure", "enabled_accessibility_services")
        app.shell("settings", "put", "secure", "accessibility_enabled", "0")


def paquet_talkback(choix, travail):
    if choix != "fdroid":
        return Path(choix)
    apk = travail / "talkback.apk"
    subprocess.run([
        "curl", "--fail", "--silent", "--show-error", "--location", "--max-time", "60",
        "https://f-droid.org/repo/com.android.talkback_370044210.apk", "-o", apk,
    ], check=True, timeout=65)
    empreinte = "c164970fcfb78af04a972e8b60770b7b998adaf38109c69f662b32e75c10d6d7"
    if sha256(apk.read_bytes()).hexdigest() != empreinte:
        raise SystemExit("L’empreinte de l’APK TalkBack ne correspond pas.")
    return apk


def compiler(projet, port):
    essais = Path(__file__).resolve().parent
    subprocess.run([essais / "preparer", projet, "--langues", "en"], check=True, timeout=180)
    preparer(projet)
    subprocess.run([essais.parent / "livraison/preparer", projet], check=True, timeout=180)
    subprocess.run([
        "./gradlew", "--no-daemon", "--console=plain", "--max-workers=2", ":interface:assembleDebug",
        ":interface:verifierFrontiereDebug",
        f"-PadresseLocale.lanterne=http://127.0.0.1:{port}",
    ], cwd=projet, check=True, timeout=300)
    return projet / "interface/build/outputs/apk/debug/interface-debug.apk"


def main():
    debut = time.monotonic()
    cli = ArgumentParser(description=__doc__)
    cli.add_argument("--api", choices=["30", "36"], required=True)
    cli.add_argument("--diagnostics", type=Path, required=True)
    cli.add_argument("--apk", type=Path)
    cli.add_argument("--talkback", nargs="?", const="fdroid", help="Contrôler l’annonce avec TalkBack ou un APK fourni.")
    cli.add_argument("--port", type=int, default=0)
    args = cli.parse_args()
    if args.apk and not args.port:
        cli.error("--apk nécessite le --port fourni à Gradle")
    sdk = Path(os.environ.get("ATELIER_SDK_AVD", os.environ["ANDROID_HOME"]))
    abi = "arm64-v8a" if platform.machine() == "arm64" else "x86_64"
    image = sdk / f"system-images/android-{args.api}/google_apis/{abi}"
    if not (image / "source.properties").is_file():
        cli.error(f"image absente : {image}")
    args.diagnostics.mkdir(parents=True, exist_ok=True)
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
                travail = Path(dossier)
                talkback = paquet_talkback(args.talkback, travail) if args.talkback else None
                apk = args.apk or compiler(travail / "application", etat.port)
                print(f"APK prêt après {time.monotonic()-debut:.1f} s", flush=True)
                os.environ.update(ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk))
                with demarrer(travail / "avd", sdk, image, None, args.diagnostics) as app:
                    route = f"tcp:{etat.port}"
                    app.adb("reverse", route, route)
                    try:
                        jouer(app, etat, apk, args.diagnostics, int(args.api))
                        allemand(app, etat)
                        if talkback:
                            verifier_talkback(app, talkback, args.diagnostics)
                    except Exception:
                        print("Derniers appels :", etat.appels[-18:], flush=True)
                        raise
                    finally:
                        app.adb("reverse", "--remove", route, check=False)
        finally:
            etat.page_anglaise.set()
            etat.sortie.set()
            serveur.shutdown()
            fil.join(timeout=5)
    print(f"Parcours API {args.api} : {time.monotonic()-debut:.1f} s", flush=True)


def interrompre(_signal, _cadre):
    raise KeyboardInterrupt


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrompre)
    main()
