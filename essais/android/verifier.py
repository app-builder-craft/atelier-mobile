"""Parcours M3b piloté par ADB dans un AVD créé et détruit par l'essai."""
from argparse import ArgumentParser
from contextlib import ExitStack
import os
from pathlib import Path
import platform
import random
import shutil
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
    action("politique", politique, port=port_http)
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


def verifier_interface(app, projet, preuve):
    debut = time.monotonic()
    apk = projet / "interface/build/outputs/apk/androidTest/debug/interface-debug-androidTest.apk"
    app.adb("install", "-t", str(apk), delai=60)
    classe = "atelier.mobile.interfaceui.ParcoursTemoinTest"
    sortie = app.shell(
        "am", "instrument", "-w", "-r", "-e", "class", f"{classe}#accueilApresRecreation",
        f"{PAQUET}.test/atelier.mobile.essai.LanceurEssais",
        delai=60,
    )
    print(sortie, flush=True)
    lignes = sortie.splitlines()
    statuts = [ligne.split(": ", 1)[1] for ligne in lignes
               if ligne.startswith("INSTRUMENTATION_STATUS_CODE: ")]
    if (f"INSTRUMENTATION_STATUS: class={classe}" not in lignes
            or "INSTRUMENTATION_STATUS: test=accueilApresRecreation" not in lignes
            or [statut for statut in statuts if statut != "2"] != ["1", "0"]
            or "INSTRUMENTATION_CODE: -1" not in lignes):
        raise RuntimeError("Le témoin Compose doit terminer son parcours sans échec ni saut.")
    journal = app.adb("logcat", "-d", "-s", "-v", "raw", "AtelierEssais:I", check=False)
    for ligne in dict.fromkeys(journal.splitlines()):
        if ligne.startswith("API "):
            print(ligne, flush=True)
    preuve.write_text(sortie + "\n")
    print(f"Témoin Compose : {time.monotonic()-debut:.1f} s", flush=True)


def main():
    options = ArgumentParser(description=__doc__)
    options.add_argument("--port", type=int, help="port console de l’AVD")
    options.add_argument("--relancer-demarrage", action="store_true")
    options.add_argument("--diagnostics", type=Path)
    options.add_argument("--temoin-interface", type=Path, help="preuve du parcours Compose exécuté")
    args = options.parse_args()
    if args.port is not None and (args.port not in range(5554, 5683, 2)):
        options.error("le port console doit être pair, entre 5554 et 5682")
    debut = time.monotonic()
    sdk = Path(os.environ["ANDROID_HOME"]).resolve()
    abi = "arm64-v8a" if platform.machine() in {"arm64", "aarch64"} else "x86_64"
    image = sdk / os.getenv("M3B_IMAGE", f"system-images/android-36/google_apis/{abi}")
    if image.name != abi or not (image / "source.properties").is_file():
        raise SystemExit(f"Image Android {abi} absente : {image}")
    if args.diagnostics:
        args.diagnostics.mkdir(parents=True, exist_ok=True)
    print(f"Image Android : {image.relative_to(sdk)}", flush=True)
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
            apks = {
                mode: compiler(travail, projet, dict(session, stockage=mode), port_http, sdk,
                               bool(args.temoin_interface) and mode == "memoire")
                for mode in ("appareil", "memoire")
            }
            photo = fabriquer_photo()
            (travail / "photo-m3b.png").write_bytes(photo)
            tentatives = 2 if args.relancer_demarrage else 1
            with ExitStack() as telephone:
                for tentative in range(1, tentatives + 1):
                    dossier = travail / f"avd-{tentative}"
                    print(f"Démarrage du téléphone, tentative {tentative}", flush=True)
                    try:
                        app = telephone.enter_context(demarrer(
                            dossier, sdk, image, args.port, args.diagnostics,
                        ))
                    except (AssertionError, RuntimeError, subprocess.TimeoutExpired) as erreur:
                        if tentative == tentatives:
                            raise
                        print(f"Démarrage échoué ({erreur}). Une relance de l’AVD.", flush=True)
                        shutil.rmtree(dossier)
                    else:
                        break

                # Le téléphone joint les deux services par sa propre boucle locale.
                for port in (port_http, port_tls):
                    app.adb("reverse", "--no-rebind", f"tcp:{port}", f"tcp:{port}")

                for mode, variantes in apks.items():
                    for variante, apk in variantes.items():
                        print(f"Essai {mode}/{variante}", flush=True)
                        etat = http if variante == "debug" else tls
                        parcours(app, etat, apk, mode, variante, port_http, photo, travail,
                                 mode == "memoire")
                        if args.temoin_interface and (mode, variante) == ("memoire", "debug"):
                            verifier_interface(app, projet, args.temoin_interface)
        print(f"Total Android : {time.monotonic()-debut:.1f} s", flush=True)


def interrompre(_signal, _cadre):
    raise KeyboardInterrupt


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrompre)
    main()
