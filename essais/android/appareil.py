"""Émulateur et serveur ADB privés du banc."""
from contextlib import contextmanager
import os
import platform
from pathlib import Path
import re
import socket
import subprocess
import time
from uuid import uuid4
from xml.etree import ElementTree

from construction import PAQUET


def attendre(test, description, delai=25):
    fin = time.monotonic() + delai
    while time.monotonic() < fin:
        resultat = test()
        if resultat:
            return resultat
        time.sleep(0.25)
    raise AssertionError(f"Attente dépassée : {description}")


def port_libre():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def arreter(processus):
    if processus.poll() is not None:
        return
    processus.terminate()
    try:
        processus.wait(timeout=12)
    except subprocess.TimeoutExpired:
        processus.kill()
        processus.wait(timeout=5)


class Appareil:
    def __init__(self, adb, env, port, console):
        self.commande = [adb, "-P", str(port)]
        self.env = env
        self.cible = ["-s", f"emulator-{console}"]
        self.console = console

    def hote(self, *args, check=True, delai=10):
        try:
            retour = subprocess.run(self.commande + list(args), env=self.env,
                                    timeout=delai, capture_output=True, text=True)
        except subprocess.TimeoutExpired:
            if check:
                raise
            return ""
        if retour.returncode and check:
            raise RuntimeError(f"ADB {args}: {retour.stderr.strip()} {retour.stdout.strip()}")
        return retour.stdout.strip() if retour.returncode == 0 else ""

    def adb(self, *args, **kw):
        return self.hote(*self.cible, *args, **kw)

    def shell(self, *args, **kw):
        return self.adb("shell", *args, **kw)

    def historique(self):
        return self.adb("logcat", "-d", "-s", "-v", "raw", "M3bTemoin:I", "AndroidRuntime:E")

    def observer(self, attendu, delai=25):
        def observe():
            journal = self.historique()
            assert f"Process: {PAQUET}," not in journal, journal
            return attendu in journal.splitlines()
        try:
            attendre(observe, attendu, delai)
        except AssertionError as erreur:
            raise AssertionError(f"{erreur}\n{self.historique()[-3500:]}") from erreur

    def lancer(self, action=None, **extras):
        arguments = [partie for cle, valeur in extras.items() for partie in ("--es", cle, str(valeur))]
        if action:
            arguments += ["--es", "essai", action]
        resultat = self.shell("am", "start", "-W", "--activity-single-top", "-n",
                              f"{PAQUET}/atelier.mobile.interfaceui.ActivitePrincipale", *arguments)
        assert "Error" not in resultat, resultat

    def action(self, action, attendu, **extras):
        self.adb("logcat", "-c")
        self.lancer(action, **extras)
        self.observer(f"{action}:{attendu}")

    def tuer(self):
        self.shell("am", "force-stop", PAQUET)
        assert not self.shell("pidof", PAQUET, check=False)

    def rouvrir(self, profil):
        self.tuer()
        self.adb("logcat", "-c")
        self.lancer()
        self.observer(f"pret:{profil}")

    def noeuds(self):
        fichier = "/data/local/tmp/m3b-fenetre.xml"
        try:
            resultat = self.shell("uiautomator", "dump", fichier, check=False, delai=12)
            if "dumped" not in resultat:
                return []
            return list(ElementTree.fromstring(self.shell("cat", fichier, check=False)).iter("node"))
        except (subprocess.SubprocessError, ElementTree.ParseError):
            return []

    def toucher(self, noeud):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", noeud.attrib["bounds"]))
        self.shell("input", "tap", str((x1+x2)//2), str((y1+y2)//2))

    def trouver(self, critere, description):
        def chercher():
            noeuds = self.noeuds()
            if any(n.get("text") == "System UI isn't responding" for n in noeuds):
                patienter = next((n for n in noeuds if n.get("resource-id") == "android:id/aerr_wait"), None)
                if patienter is not None:
                    print("Android System UI demande d’attendre.", flush=True)
                    self.toucher(patienter)
                return None
            return [noeud for noeud in noeuds if critere(noeud.attrib)]
        try:
            return attendre(chercher, description, 65)[0]
        except AssertionError:
            print([(n.get("text"), n.get("content-desc"), n.get("resource-id"))
                   for n in self.noeuds() if n.get("text") or n.get("content-desc")], flush=True)
            raise

    def preparer_photo(self, chemin):
        def dossier():
            try:
                self.shell("mkdir", "-p", "/sdcard/Download", delai=5)
                return True
            except (RuntimeError, subprocess.TimeoutExpired):
                return False
        attendre(dossier, "dossier de téléchargement accessible à ADB", 55)
        self.adb("push", str(chemin), "/sdcard/Download/photo-m3b.png", delai=20)

    def choisir_photo(self):
        menu = self.trouver(lambda n: n.get("content-desc") in {"Show roots", "Open navigation drawer"},
                           "menu du sélecteur de fichiers")
        self.toucher(menu)
        racine = self.trouver(
            lambda n: n.get("text") == "Downloads" and n.get("resource-id", "").endswith(":id/title"),
            "racine Downloads dans le menu latéral",
        )
        self.toucher(racine)

        def photo(n):
            return n.get("text") == "photo-m3b.png" or n.get("content-desc", "").startswith("photo-m3b.png")

        choix = self.trouver(lambda n: photo(n) or n.get("content-desc") == "List view",
                             "photo ou affichage en liste")
        self.toucher(choix)
        if not photo(choix.attrib):
            self.toucher(self.trouver(photo, "photo choisie"))

    def choisir_destination(self):
        sauvegarde = self.trouver(lambda n: n.get("text", "").casefold() == "save", "bouton Save")
        self.toucher(sauvegarde)


@contextmanager
def demarrer(travail, sdk, image):
    debut = time.monotonic()
    maison = travail / "android"
    racine = maison / "avd"
    nom = f"m3b-{uuid4().hex[:8]}"
    avd = racine / f"{nom}.avd"
    avd.mkdir(parents=True)
    abi = image.name
    cpu = "arm64" if abi == "arm64-v8a" else abi
    api = image.parents[1].name
    (racine / f"{nom}.ini").write_text(f"path={avd}\ntarget={api}\n")
    (avd / "config.ini").write_text(
        f"AvdId={nom}\nabi.type={abi}\nhw.cpu.arch={cpu}\n"
        f"image.sysdir.1={image.relative_to(sdk)}/\n"
        "hw.ramSize=2048\nhw.cpu.ncore=4\nhw.lcd.width=720\nhw.lcd.height=1280\n"
        "hw.lcd.density=240\ndisk.dataPartition.size=3G\n"
    )
    adb_port = port_libre()
    console = next(p for p in range(5570, 5586, 2) if libres(p, p+1))
    env = dict(os.environ, ANDROID_USER_HOME=str(maison), ANDROID_EMULATOR_HOME=str(maison),
               ANDROID_AVD_HOME=str(racine), ANDROID_ADB_SERVER_PORT=str(adb_port), TMPDIR=str(maison),
               ANDROID_EMULATOR_WAIT_TIME_BEFORE_KILL="5")
    appareil = Appareil(sdk / "platform-tools/adb", env, adb_port, console)
    journal = travail / "emulateur.log"
    with (travail / "adb.log").open("w") as log_adb, journal.open("w") as log_emu:
        adb = subprocess.Popen(appareil.commande + ["--one-device", nom, "nodaemon", "server"], env=env,
                               stdout=log_adb, stderr=log_adb)
        emu = None
        try:
            attendre(lambda: ouvert(adb_port), "serveur ADB isolé", 10)
            gpu = "host" if platform.system() == "Darwin" else "swiftshader_indirect"
            emu = subprocess.Popen(
                [sdk / "emulator/emulator", "-avd", nom, "-no-window", "-no-audio", "-no-snapshot",
                 "-no-metrics", "-no-boot-anim", "-skip-adb-auth", "-memory", "2048", "-lowram",
                 "-gpu", gpu, "-port", str(console),
                 "-prop", "persist.sys.locale=en-US"],
                env=env, stdout=log_emu, stderr=log_emu,
            )

            def allume():
                assert emu.poll() is None, f"Émulateur arrêté : {emu.returncode}"
                return appareil.shell("getprop", "sys.boot_completed", check=False, delai=8) == "1"
            attendre(allume, "démarrage Android", 220)
            assert appareil.adb("emu", "avd", "name").splitlines()[0] == nom
            version = appareil.shell("getprop", "ro.build.version.sdk")
            memoire = int(appareil.shell("head", "-1", "/proc/meminfo").split()[1])
            assert 1750 * 1024 < memoire <= 2048 * 1024, memoire
            appareil.shell("input", "keyevent", "KEYCODE_WAKEUP")
            appareil.shell("wm", "dismiss-keyguard")
            for cle in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
                appareil.shell("settings", "put", "global", cle, "0")
            print(f"API {version}, {memoire} Kio visibles, démarrage : {time.monotonic()-debut:.1f} s",
                  flush=True)
            yield appareil
        except BaseException:
            lignes = journal.read_text().splitlines()
            print("\n".join(ligne for ligne in lignes if "pubkey=" not in ligne)[-4500:], flush=True)
            if emu and emu.poll() is None:
                print(appareil.historique()[-4000:], flush=True)
            raise
        finally:
            if emu:
                arreter(emu)
            arreter(adb)


def ouvert(port):
    with socket.socket() as sock:
        return sock.connect_ex(("127.0.0.1", port)) == 0


def libres(*ports):
    with socket.socket() as premier, socket.socket() as second:
        try:
            premier.bind(("127.0.0.1", ports[0]))
            second.bind(("127.0.0.1", ports[1]))
            return True
        except OSError:
            return False
