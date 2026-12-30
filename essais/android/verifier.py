"""Parcours M3b piloté par ADB dans un AVD créé et détruit par l'essai."""
import os
from pathlib import Path
import platform
import random
import signal
import struct
import subprocess
import tempfile
import time
import zlib

from appareil import attendre, demarrer
from construction import PAQUET, certificats, compiler, lancer, preparer
from service import Etat, FICHIER, servir


def fabriquer_photo():
    def bloc(nom, octets):
        return struct.pack(">I", len(octets)) + nom + octets + struct.pack(">I", zlib.crc32(nom + octets))
    des = random.Random(31)
    image = b"".join(b"\x00" + des.randbytes(400*3) for _ in range(400))
    return (b"\x89PNG\r\n\x1a\n" + bloc(b"IHDR", struct.pack(">IIBBBBB", 400, 400, 8, 2, 0, 0, 0))
            + bloc(b"IDAT", zlib.compress(image)) + bloc(b"IEND", b""))


def parcours(app, etat, apk, mode, variante, port_http, photo, travail, court=False):
    debut = time.monotonic()
    etat.__init__()
    app.adb("uninstall", PAQUET, check=False)
    app.adb("install", str(apk), delai=60)
    app.rouvrir("connexion")
    action = app.action
    profil = "Mina:/port:true"
    connexion = "succes:" + profil
    politique = "true:false:204" if variante == "debug" else "false:false:bloque"
    def relire_politique():
        app.adb("logcat", "-c")
        app.lancer("politique", port=port_http)
        retour = attendre(
            lambda: next((l for l in app.historique().splitlines() if l.startswith("politique:")), None),
            "sonde de politique réseau",
            12,
        )
        return retour == f"politique:{politique}"
    attendre(relire_politique, f"politique {variante} : {politique}", 45)
    action("connexion", connexion)
    action("lire", "lignes=0")
    action("accepte", "succes")
    action("refuse", "refus-403")
    etat.droit = False
    action("connexion", "succes:Mina:/port:false")
    action("interdit", "droit-manquant")
    assert ("POST", "/ordre", "interdit") not in etat.entrees
    etat.droit = True
    action("connexion", connexion)

    etat.coupure = True
    action("lire", "injoignable")
    etat.coupure = False
    action("lire", "lignes=0")

    app.lancer("tardif")
    attendre(lambda: ("POST", "/ordre", "tardif") in etat.entrees, "écriture tardive reçue")
    action("sortie", "succes:connexion")
    etat.tardif.set()
    app.observer("tardif:session-fermee")
    action("connexion", connexion)

    etat.reprise.clear()
    app.lancer("interrompu")
    interrompu = ("POST", "/ordre", "interrompu")
    attendre(lambda: interrompu in etat.entrees, "écriture reçue avant la mort du processus")
    app.tuer()
    etat.interrompu.set()
    etat.droit = False
    if mode == "appareil":
        app.rouvrir("Mina:/port:true")
        attendre(lambda: ("GET", "/session-courante", None) in etat.entrees, "relecture serveur")
        action("lire", "lignes=0")
        action("interdit", "refus-403")
        etat.reprise.set()
        attendre(lambda: profil_courant(app, "Mina:/port:false"), "droits rafraîchis")
        action("interdit", "droit-manquant")
    else:
        app.rouvrir("connexion")
        assert ("GET", "/session-courante", None) not in etat.entrees
        etat.droit = True
        action("connexion", connexion)
    assert etat.entrees.count(interrompu) == 1, "Écriture rejouée"

    etat.expiree = True
    action("lire", "refus-401")
    app.rouvrir("connexion")
    etat.droit = True
    if mode == "appareil" and not court:
        for incident in ("illisible", "cle-perdue"):
            action("connexion", connexion)
            action(incident, "effectue")
            app.rouvrir("connexion")
    action("connexion", connexion)
    action("sortie", "succes:connexion")
    app.rouvrir("connexion")
    partiel = time.monotonic()-debut
    print(f"{mode}/{variante} : réseau, droits et reprise vérifiés en {partiel:.1f} s", flush=True)
    if not court:
        action("connexion", connexion)
        fichiers(app, etat, photo, travail)
    print(f"Parcours {mode}/{variante} : {time.monotonic()-debut:.1f} s", flush=True)



def fichiers(app, etat, photo, travail):
    app.preparer_photo(travail / "photo-m3b.png")
    app.action("photo", "choix")
    app.choisir_photo()
    app.observer("photo:succes")
    assert photo == etat.photo, "Photo modifiée"
    telecharger(app, travail)


def telecharger(app, travail):
    app.shell("rm", "-f", "/sdcard/Download/edition-m3b.pdf")
    app.action("telecharger", "choix")
    app.choisir_destination()
    app.observer("rangement:true")
    destination = travail / "edition-recue.bin"
    app.adb("pull", "/sdcard/Download/edition-m3b.pdf", str(destination))
    assert destination.read_bytes() == FICHIER, "Téléchargement modifié"

def profil_courant(app, attendu):
    app.lancer("profil")
    return f"profil:{attendu}" in app.historique().splitlines()


def images_installees(sdk):
    abi = "arm64-v8a" if platform.machine() in {"arm64", "aarch64"} else "x86_64"
    candidates = [p.parent for p in (sdk / "system-images").glob(f"*/*/{abi}/source.properties")]
    demande = os.getenv("M3B_IMAGE", f"system-images/android-36/google_apis/{abi}")
    principal = sdk / demande
    assert principal in candidates, f"Image absente : {principal}"
    ancien = sorted(p for p in candidates if p.parents[1].name == "android-28")
    if not ancien:
        print("API 28 : aucune image compatible installée.", flush=True)
    return list(dict.fromkeys([principal, *ancien[:1]]))


def main():
    debut = time.monotonic()
    sdk = Path(os.environ["ANDROID_HOME"]).resolve()
    compiler_seul = os.getenv("M3B_COMPILER_SEUL") == "1"
    images = [] if compiler_seul else images_installees(sdk)
    with tempfile.TemporaryDirectory(prefix="m3b-") as repertoire:
        travail = Path(repertoire)
        ca, cert, cle = certificats(travail)
        lancer(Path(os.environ["JAVA_HOME"]) / "bin/keytool", "-genkeypair", "-keyalg", "RSA",
               "-keystore", travail / "temoin.jks", "-storepass", "temoin-m3b", "-keypass", "temoin-m3b",
               "-alias", "temoin", "-dname", "CN=Témoin M3b", "-validity", "3",
               capture_output=True)
        http, tls = Etat(), Etat()
        with servir(http) as port_http, servir(tls, cert, cle) as port_tls:
            projet, session = preparer(travail, ca, port_tls)
            apks = {}
            for mode in (("appareil",) if compiler_seul else ("appareil", "memoire")):
                apks[mode] = compiler(travail, projet, dict(session, stockage=mode), port_http, sdk)
            if compiler_seul:
                print(f"Contrôles JVM, manifestes et APK : {time.monotonic()-debut:.1f} s", flush=True)
                return
            photo = fabriquer_photo()
            (travail / "photo-m3b.png").write_bytes(photo)
            erreurs = []
            for index, image in enumerate(images):
                dossier = travail / f"avd-{index}"
                dossier.mkdir()
                with demarrer(dossier, sdk, image) as app:
                    for mode, variantes in apks.items():
                        for variante, apk in variantes.items():
                            etat = http if variante == "debug" else tls
                            try:
                                parcours(app, etat, apk, mode, variante, port_http, photo, travail,
                                         mode == "memoire")
                            except (AssertionError, RuntimeError, subprocess.TimeoutExpired) as erreur:
                                erreurs.append(f"{image.parents[1].name}/{mode}/{variante} : {erreur}")
                                print(erreurs[-1], flush=True)
            assert not erreurs, "\n".join(erreurs)
        print(f"Total Android : {time.monotonic()-debut:.1f} s", flush=True)


def interrompre(_signal, _cadre):
    raise KeyboardInterrupt


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrompre)
    main()
