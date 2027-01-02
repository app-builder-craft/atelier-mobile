"""Part d’une coque neuve et éprouve les API Android avec un service en boucle locale."""
from argparse import ArgumentParser
from email import policy
from email.parser import BytesParser
from http.server import ThreadingHTTPServer
import json
import os
from pathlib import Path
import platform
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import threading

ESSAI = Path(__file__).resolve().parent
ATELIER = ESSAI.parents[1]
sys.path.insert(0, str(ESSAI.parent / "android"))
from appareil import attendre, demarrer
from service import Etat, JETON, Requete

PAQUET = "example.porte.mobile"
ACTIVITE = f"{PAQUET}/atelier.mobile.interfaceui.ActivitePrincipale"
PREF = "shared_prefs/reglage.xml"
MARQUE = "preference-fictive-Mina"


class Telephone(Requete):
    def do_POST(self):
        if self.path != "/preuve":
            return self.traiter()
        assert self.headers.get("Authorization") == f"Bearer {JETON}"
        entete = f"Content-Type: {self.headers['Content-Type']}\r\n\r\n".encode()
        partie, = BytesParser(policy=policy.default).parsebytes(entete + self.lire()).iter_parts()
        assert partie.get_filename() == "preuve.jpg"
        assert partie.get_param("name", header="content-disposition") == "fichier"
        assert partie.get_content_type() == "image/jpeg"
        jpeg = partie.get_payload(decode=True)
        assert jpeg.startswith(b"\xff\xd8") and jpeg.endswith(b"\xff\xd9") and len(jpeg) > 1024
        etat = self.server.etat
        etat.photo = jpeg
        if etat.refuser_photo:
            return self.repondre(422, {"message": "Refus inventé"}, "application/problem+json")
        self.repondre(204)


def ecrire(fichier, avant, apres):
    contenu = fichier.read_text()
    assert avant in contenu, (fichier, avant)
    fichier.write_text(contenu.replace(avant, apres, 1))


def preparer(projet, port):
    subprocess.run([ATELIER / "creer.sh", "Porte témoin", PAQUET, projet], check=True, timeout=230)
    source = projet / "interface/src/main"
    shutil.copyfile(ESSAI / "ActivitePrincipale.kt", source / "java/atelier/mobile/interfaceui/ActivitePrincipale.kt")
    shutil.copyfile(ESSAI / "strings.xml", source / "res/values/telephone.xml")
    manifeste = source / "AndroidManifest.xml"
    ecrire(manifeste, '<manifest xmlns:android="http://schemas.android.com/apk/res/android">',
           '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
           '    xmlns:tools="http://schemas.android.com/tools">')
    ecrire(manifeste, "    <application", '''    <uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />
    <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"
        android:usesPermissionFlags="onlyForLocationButton" tools:targetApi="37" />
    <uses-permission android:name="android.permission.USE_LOCATION_BUTTON" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <application''')
    ecrire(manifeste, "        <activity", '''        <provider android:name=".PhotoTemoin"
            android:authorities="${applicationId}.photo"
            android:exported="false" android:grantUriPermissions="true">
            <meta-data android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/chemins_photo" />
        </provider>
        <activity''')
    (source / "res/xml/chemins_photo.xml").write_text('<paths><cache-path name="prise" path="prise/" /></paths>\n')
    with (projet / "interface/autorisations.txt").open("a") as fichier:
        fichier.write(
            "android.permission.ACCESS_COARSE_LOCATION = Dégradation proposée par Android lors du choix de précision.\n"
            "android.permission.ACCESS_FINE_LOCATION = Lire la coordonnée du point choisi pour la preuve ponctuelle.\n"
            "android.permission.USE_LOCATION_BUTTON = Afficher le bouton système de localisation ponctuelle.\n"
            "android.permission.POST_NOTIFICATIONS = Afficher l’avis que la personne demande.\n"
        )
    catalogue = projet / "gradle/libs.versions.toml"
    ecrire(catalogue, "[libraries]", '''[libraries]
porte-position = { module = "com.google.android.gms:play-services-location", version = "21.4.0" }
porte-bouton-position = { module = "androidx.core.locationbutton:locationbutton-compose", version = "1.0.0-alpha01" }''')
    gradle = projet / "interface/build.gradle.kts"
    ecrire(gradle, "    implementation(libs.activity.compose)", '''    implementation(libs.activity.compose)
    implementation(libs.porte.position)
    implementation(libs.porte.bouton.position)''')
    modele = ESSAI.parent / "moteur/port"
    contrat = json.loads((modele / "contrats/port.json").read_text())
    operations = {op["id"]: op for op in contrat["operations"]}
    entree = operations["entrer"]
    connexion = next(m for m in contrat["models"] if m["id"] == "session")
    contrat["models"].append(dict(connexion, id="profil", fields=[
        champ for champ in connexion["fields"] if champ["name"] != "jeton"
    ]))
    succes = entree["responses"][0]
    contrat["operations"].append(dict(
        entree, id="session-courante", method="GET", path="/session-courante",
        access=operations["parcourir"]["access"], request={"parameters": []},
        responses=[dict(succes, body=dict(succes["body"], model_id="profil"))],
    ))
    operations["deposer"]["access"] = operations["modifier"]["access"]
    operations["deposer"]["responses"].append(dict(operations["modifier"]["responses"][1], status=422))
    destination = projet / "moteur/contrats"
    destination.mkdir()
    (destination / "port.json").write_text(json.dumps(contrat))
    session = json.loads((modele / "session.json").read_text())
    session.update(stockage="memoire", refresh={"operation_ref": {"operation_id": "session-courante"}})
    (projet / "moteur/session.json").write_text(json.dumps(session))
    journal = projet.parent / "gradle.log"
    commande = [projet / "gradlew", "--no-daemon", "--console=plain", "--max-workers=2", "--build-cache",
                f"-PadresseLocale.port=http://127.0.0.1:{port}"]
    with journal.open("w") as log:
        try:
            # Cette copie jetable approuve les empreintes de ses deux nouvelles bibliothèques Google.
            for taches in (("--write-locks", "--write-verification-metadata", "sha256", ":interface:assembleDebug"),
                            (":interface:assembleDebug", ":interface:testDebugUnitTest", ":interface:lintDebug")):
                subprocess.run(commande + list(taches), cwd=projet, stdout=log, stderr=log,
                               check=True, timeout=330)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            rapport = projet / "interface/build/intermediates/lint_intermediate_text_report/debug/lintReportDebug/lint-results-debug.txt"
            if rapport.is_file():
                print(rapport.read_text(), flush=True)
            print(journal.read_text()[-12500:], flush=True)
            raise
    return projet / "interface/build/outputs/apk/debug/interface-debug.apk"


def toucher(appareil, criteres, description=None):
    def trouver():
        cible = next((n for n in appareil.ecran() if criteres(n)), None)
        if cible is None:
            return False
        appareil.toucher(cible)
        return True
    appareil.piloter(trouver, description or "bouton")


def porte(noeud, mots):
    attendus = {m.casefold() for m in mots}
    return any(noeud.get(cle, "").strip().casefold() in attendus for cle in ("text", "content-desc"))


def texte(appareil, *mots):
    toucher(appareil, lambda n: porte(n, mots), "/".join(mots))


def repondre(appareil, attendu, *mots, geste=lambda: None):
    """Répond à Android jusqu’à ce que l’application reçoive la réponse.

    Android ignore un appui pendant l’ouverture de sa fenêtre, et la lecture d’écran peut
    encore montrer cette fenêtre après sa fermeture. Seule l’application dit que c’est fait."""
    texte(appareil, *mots)

    def recue():
        geste()
        if attendu in appareil.recent().splitlines():
            return True
        if PAQUET not in appareil.premier_plan():
            cible = next((n for n in appareil.ecran() if porte(n, mots)), None)
            if cible is not None:
                appareil.toucher(cible)
        return False
    appareil.piloter(recue, f"{attendu}, après « {mots[0]} »")


def id_bouton(appareil, identifiant):
    toucher(appareil, lambda n: n.get("resource-id", "").endswith(":id/" + identifiant), identifiant)


def ouvrir(appareil):
    appareil.reperer()
    appareil.shell("am", "start", "-W", "-n", ACTIVITE, delai=45)
    appareil.observer("Droit absent")


def reglage_absent(appareil):
    fichiers = appareil.shell("run-as", PAQUET, "ls", "shared_prefs").splitlines()
    assert all(not nom.startswith("reglage.xml") for nom in fichiers), fichiers


def parcours(appareil, apk, port, api, etat):
    appareil.adb("reverse", f"tcp:{port}", f"tcp:{port}")
    appareil.adb("install", str(apk), delai=50)
    ouvrir(appareil)

    def action(bouton, resultat):
        appareil.reperer()
        texte(appareil, bouton)
        appareil.observer(resultat)

    def prendre(attendu):
        appareil.reperer()
        texte(appareil, "Prendre une photo")
        id_bouton(appareil, "shutter_button")
        id_bouton(appareil, "done_button")
        appareil.observer(attendu)
        assert not appareil.shell("run-as", PAQUET, "ls", "cache/prise")

    action("Connexion témoin", "Droit accordé")
    action("Garder le réglage", "Réglage gardé")
    assert MARQUE in appareil.shell("run-as", PAQUET, "cat", PREF)
    prendre("Photo envoyée")
    assert etat.photo, "Le serveur local doit recevoir le JPEG"
    etat.photo = None
    etat.refuser_photo = True
    prendre("Photo refusée")
    assert etat.photo, "Le refus doit concerner un vrai envoi"
    etat.refuser_photo = False
    etat.droit = False
    action("Relire les droits", "Droit absent")
    reglage_absent(appareil)
    etat.droit = True
    action("Relire les droits", "Droit accordé")
    action("Garder le réglage", "Réglage gardé")
    assert MARQUE in appareil.shell("run-as", PAQUET, "cat", PREF)
    action("Déconnexion", "Droit absent")
    reglage_absent(appareil)
    appareil.shell("am", "force-stop", PAQUET)
    ouvrir(appareil)
    reglage_absent(appareil)
    print("Photo JPEG via le moteur : acceptée et refusée ; réglage effacé après droit retiré et déconnexion.", flush=True)

    position = "Use precise location"
    appareil.reperer()
    texte(appareil, position, "Utiliser la position précise")
    repondre(appareil, "Position refusée", "Don’t allow", "Don't allow", "Deny")
    appareil.reperer()
    texte(appareil, position, "Utiliser la position précise")
    repondre(appareil, "Position lue", "While using the app",
             geste=lambda: appareil.adb("emu", "geo", "fix", "2", "48"))
    appareil.shell("am", "start", "-W", "-a", "android.settings.APPLICATION_DETAILS_SETTINGS",
                   "-d", f"package:{PAQUET}")
    texte(appareil, "Permissions")
    texte(appareil, "Location")
    texte(appareil, "Don’t allow", "Don't allow", "Deny")
    def position_retiree():
        paquet = appareil.shell("dumpsys", "package", PAQUET)
        return "ACCESS_FINE_LOCATION: granted=false" in paquet and "ACCESS_COARSE_LOCATION: granted=false" in paquet
    attendre(position_retiree, "retrait de la position dans les réglages")
    ouvrir(appareil)
    appareil.reperer()
    texte(appareil, position, "Utiliser la position précise")
    repondre(appareil, "Position refusée", "Don’t allow", "Don't allow", "Deny")
    reglage_absent(appareil)
    print("Position : refus, lecture de la coordonnée simulée et retrait dans les réglages.", flush=True)

    def notification_presente():
        notifications = appareil.shell("dumpsys", "notification")
        return re.search(rf"NotificationRecord\([^\n]*pkg={re.escape(PAQUET)}[^\n]*id=1\b", notifications)

    if api >= 33:
        appareil.reperer()
        texte(appareil, "Notifier")
        repondre(appareil, "Notification refusée", "Don’t allow", "Don't allow", "Deny")
        assert not notification_presente()
        appareil.reperer()
        texte(appareil, "Notifier")
        repondre(appareil, "Notification publiée", "Allow")
    else:
        action("Notifier", "Notification publiée")
    attendre(notification_presente, "avis remis à Android")
    print(f"VERT Android {api} : notification installée sur le système.", flush=True)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--api", type=int, choices=(30, 36), required=True)
    parser.add_argument("--sdk-emulateur", type=Path)
    parser.add_argument("--diagnostics", type=Path)
    options = parser.parse_args()
    sdk = options.sdk_emulateur or Path(os.environ["ANDROID_HOME"])
    abi = "arm64-v8a" if platform.machine() in {"arm64", "aarch64"} else "x86_64"
    image = sdk / f"system-images/android-{options.api}/google_apis/{abi}"
    assert (image / "source.properties").is_file(), f"Image Android manquante : {image}"
    if options.diagnostics:
        options.diagnostics.mkdir(parents=True, exist_ok=True)
    etat = Etat()
    etat.refuser_photo = False
    with tempfile.TemporaryDirectory(prefix="porte-telephone-") as dossier:
        travail = Path(dossier)
        with ThreadingHTTPServer(("127.0.0.1", 0), Telephone) as serveur:
            serveur.etat = etat
            fil = threading.Thread(target=serveur.serve_forever, daemon=True)
            fil.start()
            try:
                apk = preparer(travail / "coque", serveur.server_port)
                with demarrer(travail, sdk, image, None, options.diagnostics, camera=True, paquet=PAQUET) as appareil:
                    parcours(appareil, apk, serveur.server_port, options.api, etat)
            finally:
                serveur.shutdown()
                fil.join(timeout=3)


if __name__ == "__main__":
    def arret(sig, _):
        raise SystemExit(128 + sig)

    signal.signal(signal.SIGTERM, arret)
    main()
