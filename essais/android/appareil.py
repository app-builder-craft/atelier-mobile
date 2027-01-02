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
from service import JETON, MOT_DE_PASSE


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
    def __init__(self, adb, env, port, console, paquet=PAQUET):
        self.paquet = paquet
        self.tunnels = set()
        self.pertes = 0
        self.commande = [adb, "-P", str(port)]
        self.env = env
        self.cible = ["-s", f"emulator-{console}"]
        self.console = console
        self.repere = None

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

    def tunnel(self, port, ouvert=True):
        route = f"tcp:{port}"
        if ouvert:
            self.adb("reverse", route, route)
            self.tunnels.add(route)
        else:
            self.tunnels.discard(route)
            self.adb("reverse", "--remove", route)

    def retablir(self):
        """ADB coupe parfois sa liaison avec l’émulateur et oublie ses tunnels : les rouvrir."""
        if not self.tunnels:
            return
        ouverts = self.adb("reverse", "--list", check=False).split()
        for route in sorted(self.tunnels):
            if route not in ouverts:
                self.adb("reverse", route, route, check=False)
                if route in self.adb("reverse", "--list", check=False).split():
                    self.pertes += 1
                    print(f"ADB avait perdu le tunnel {route} : rouvert", flush=True)

    def historique(self, **options):
        journal = self.adb("logcat", "-d", "-s", "-v", "raw", "M3bTemoin:I", "AndroidRuntime:E", **options)
        for secret in (JETON, JETON.split("|", 1)[-1], MOT_DE_PASSE):
            journal = journal.replace(secret, "[masqué]")
        return journal

    def reperer(self):
        # Sur Android 9, « logcat -c » peut laisser d’anciennes lignes. Un repère unique
        # sépare chaque geste des réponses précédentes, sans dépendre de cet effacement.
        self.repere = f"repere:{uuid4().hex}"
        self.shell("log", "-p", "i", "-t", "M3bTemoin", self.repere)

    def recent(self):
        self.retablir()
        # Une lecture manquée pendant une coupure d’ADB se refait au tour suivant.
        journal = self.historique(check=False)
        return journal.rpartition(self.repere)[2] if self.repere and self.repere in journal else ""

    def diagnostics(self, dossier, nom):
        journal = self.historique(check=False, delai=6)
        if journal:
            (dossier / f"{nom}-application.log").write_text(journal + "\n")
        else:
            print("Journal de l’application indisponible.", flush=True)
        # Dit si Android a recréé l’écran ou arrêté l’application pendant l’essai.
        evenements = self.adb("logcat", "-d", "-b", "events", "-v", "time", check=False, delai=6)
        (dossier / f"{nom}-evenements.log").write_text(
            "\n".join(ligne for ligne in evenements.splitlines() if self.paquet in ligne)[-8000:] + "\n")
        resultat = subprocess.run(self.commande + self.cible + ["exec-out", "screencap", "-p"],
                                  env=self.env, timeout=8, capture_output=True)
        if resultat.returncode == 0 and resultat.stdout.startswith(b"\x89PNG\r\n\x1a\n"):
            (dossier / f"{nom}-ecran.png").write_bytes(resultat.stdout)
        else:
            print("Capture d’écran indisponible.", flush=True)

    def observer(self, attendu, delai=25):
        def observe():
            journal = self.recent()
            assert f"Process: {self.paquet}," not in journal, journal
            return attendu in journal.splitlines()
        try:
            attendre(observe, attendu, delai)
        except AssertionError as erreur:
            raise AssertionError(f"{erreur}\n{self.historique(check=False)[-3500:]}") from erreur

    def lancer(self, action=None, **extras):
        arguments = [partie for cle, valeur in extras.items() for partie in ("--es", cle, str(valeur))]
        if action:
            arguments += ["--es", "essai", action]
        resultat = self.shell("am", "start", "-W", "--activity-single-top", "-n",
                              f"{self.paquet}/atelier.mobile.interfaceui.ActiviteRaccord", *arguments)
        assert "Error" not in resultat, resultat

    def action(self, action, attendu, **extras):
        self.reperer()
        self.lancer(action, **extras)
        self.observer(f"{action}:{attendu}")

    def tuer(self):
        self.shell("am", "force-stop", self.paquet)
        assert not self.shell("pidof", self.paquet, check=False)

    def rouvrir(self, profil):
        self.tuer()
        self.reperer()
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

    def ecran(self):
        self.retablir()
        noeuds = self.noeuds()
        if any(n.get("text") == "System UI isn't responding" for n in noeuds):
            patienter = next((n for n in noeuds if n.get("resource-id") == "android:id/aerr_wait"), None)
            if patienter is not None:
                print("Android System UI demande d’attendre.", flush=True)
                self.toucher(patienter)
            return []
        return noeuds

    def premier_plan(self):
        """La fenêtre qui reçoit vraiment les gestes, selon Android."""
        fenetres = self.shell("dumpsys", "window", check=False)
        return next((ligne.strip() for ligne in fenetres.splitlines() if "mCurrentFocus=" in ligne), "")

    def piloter(self, test, description):
        try:
            return attendre(test, description, 65)
        except AssertionError:
            print([(n.get("text"), n.get("content-desc"), n.get("resource-id"))
                   for n in self.noeuds() if n.get("text") or n.get("content-desc")],
                  self.premier_plan(), "tunnels :", self.adb("reverse", "--list", check=False), flush=True)
            raise

    def traverser(self, gestes, description, clavier=lambda _: False):
        # Un appui donné pendant une animation se perd sans erreur. Chaque tour relit
        # l’écran et fait le geste suivant, jusqu’au retour dans l’application.
        def dans_application(noeuds):
            return any(n.get("package") == self.paquet for n in noeuds)

        def ouvert():
            noeuds = self.ecran()
            return bool(noeuds) and not dans_application(noeuds)

        appuis = 0

        def avancer():
            nonlocal appuis
            noeuds = self.ecran()
            if dans_application(noeuds):
                return True
            cibles = (n for critere in gestes(noeuds) for n in noeuds if critere(n.attrib))
            if (cible := next(cibles, None)) is None:
                return False
            appuis += clavier(cible.attrib)
            if appuis > 2:
                self.shell("input", "keyevent", "KEYCODE_TAB", "KEYCODE_ENTER")
            else:
                self.toucher(cible)
            return False
        self.piloter(ouvert, "sélecteur de fichiers")
        self.piloter(avancer, description)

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
        def menu(n):
            # DocumentsUI 9 nomme ce bouton « Show roots ». Le geste ouvre les mêmes racines.
            return n.get("content-desc") in {"Show roots", "Open navigation drawer"}

        def racine(n):
            return n.get("text") == "Downloads" and n.get("resource-id", "").endswith(":id/title")

        def liste(n):
            return n.get("content-desc") == "List view"

        def photo(n):
            return n.get("text") == "photo-m3b.png" or n.get("content-desc", "").startswith("photo-m3b.png")

        def gestes(noeuds):
            lateral = any(racine(n.attrib) for n in noeuds)
            dossier = any(n.get("text") == "Downloads" for n in noeuds)
            return (liste, photo) if dossier and not lateral else (racine, menu)
        # Le sélecteur d’Android 11 suit le doigt et le clavier, mais ignore l’appui d’ADB sur un fichier.
        self.traverser(gestes, "photo choisie", clavier=photo)

    def choisir_destination(self):
        self.traverser(lambda _: (lambda n: n.get("text", "").casefold() == "save",), "bouton Save")


@contextmanager
def demarrer(travail, sdk, image, console, diagnostics, *, camera=False, paquet=PAQUET):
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
        # L’émulateur impose 6 Gio au premier démarrage dès l’API 24.
        "hw.lcd.density=240\ndisk.dataPartition.size=6G\n"
        + ("hw.camera.back=emulated\nhw.camera.front=none\n" if camera else "")
    )
    adb_port = port_libre()
    if console is None:
        console = next((p for p in range(5570, 5586, 2) if libres(p, p+1)), None)
    if console is None or not libres(console, console + 1):
        raise RuntimeError(f"Port console indisponible : {console}")
    env = dict(os.environ, ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk),
               ANDROID_USER_HOME=str(maison), ANDROID_EMULATOR_HOME=str(maison),
               ANDROID_AVD_HOME=str(racine), ANDROID_ADB_SERVER_PORT=str(adb_port), TMPDIR=str(maison),
               ADB_USB="0", ADB_MDNS="0", ADB_MDNS_AUTO_CONNECT="",
               ADB_LOCAL_TRANSPORT_MAX_PORT=str(max(5585, console + 1)),
               ANDROID_EMULATOR_WAIT_TIME_BEFORE_KILL="5")
    appareil = Appareil(sdk / "platform-tools/adb", env, adb_port, console, paquet)
    journal = travail / "emulateur.log"
    with (travail / "adb.log").open("w") as log_adb, journal.open("w") as log_emu:
        adb = subprocess.Popen(appareil.commande + ["--one-device", nom, "nodaemon", "server"], env=env,
                               stdout=log_adb, stderr=log_adb)
        emu = None
        try:
            attendre(lambda: ouvert(adb_port), "serveur ADB isolé", 10)
            mac = platform.system() == "Darwin"
            gpu = "host" if mac else "swiftshader"
            emu = subprocess.Popen(
                [sdk / "emulator/emulator", "-avd", nom, "-no-window", "-no-audio", "-no-snapshot",
                 "-no-metrics", "-no-boot-anim", "-skip-adb-auth", "-memory", "2048", "-lowram",
                 "-gpu", gpu, "-accel", "on", "-port", str(console)],
                env=env, stdout=log_emu, stderr=log_emu,
            )

            def allume():
                assert emu.poll() is None, f"Émulateur arrêté : {emu.returncode}"
                return (appareil.shell("getprop", "sys.boot_completed", check=False, delai=8) == "1"
                        and appareil.shell("service", "check", "package", check=False) == "Service package: found")
            attendre(allume, "démarrage Android", 220 if mac else 150)
            assert appareil.adb("emu", "avd", "name").splitlines()[0] == nom
            version = appareil.shell("getprop", "ro.build.version.sdk")
            # La version mineure (37.2) vient du dossier de l’image. Le téléphone ne publie que la majeure.
            attendu = api.removeprefix("android-").partition(".")[0]
            assert version == attendu, f"API attendue {attendu}, démarrée {version}"
            # Les libellés que pilote le banc proviennent de DocumentsUI en anglais.
            langue = (appareil.shell("getprop", "persist.sys.locale")
                      or appareil.shell("getprop", "ro.product.locale"))
            assert langue == "en-US", f"Langue du sélecteur attendue en-US, trouvée {langue}"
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
            lignes = journal.read_text(errors="replace").splitlines()
            extrait = "\n".join(ligne for ligne in lignes if "pubkey=" not in ligne)[-4500:]
            print(extrait, flush=True)
            if diagnostics:
                (diagnostics / f"{travail.name}-emulateur.log").write_text(extrait + "\n")
                (diagnostics / f"{travail.name}-adb.log").write_text(
                    (travail / "adb.log").read_text(errors="replace")[-8000:])
                if emu and emu.poll() is None:
                    try:
                        appareil.diagnostics(diagnostics, travail.name)
                    except (OSError, RuntimeError, subprocess.TimeoutExpired) as erreur:
                        print(f"Diagnostics ADB indisponibles : {erreur}", flush=True)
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
