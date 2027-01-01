"""Les mêmes pièces sont lues par Ivy sur deux ports, puis depuis le cache."""
from contextlib import contextmanager
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from threading import Thread
from time import monotonic
from urllib.parse import urlsplit
from zipfile import ZipFile

ATELIER = Path(__file__).resolve().parents[2]


class Depot(SimpleHTTPRequestHandler):
    def serve(self, corps):
        if "Authorization" in self.headers:
            self.send_error(403)
            return
        if urlsplit(self.path).query != "piece=publique":
            self.send_error(404)
            return
        super().do_GET() if corps else super().do_HEAD()

    def do_GET(self):
        self.serve(True)

    def do_HEAD(self):
        self.serve(False)


@contextmanager
def serveur(gestionnaire):
    with ThreadingHTTPServer(("127.0.0.1", 0), gestionnaire) as http:
        fil = Thread(target=http.serve_forever, daemon=True)
        fil.start()
        try:
            yield f"http://127.0.0.1:{http.server_port}"
        finally:
            http.shutdown()
            fil.join()


@contextmanager
def depots(racine):
    # Seules les pièces du dépôt sont redirigées : rien de la requête ne revient dans la réponse.
    connues = {f"/{p.relative_to(racine)}": f"/{p.relative_to(racine)}" for p in racine.rglob("*")}
    with serveur(partial(Depot, directory=str(racine))) as pieces:
        class Redirection(SimpleHTTPRequestHandler):
            def do_GET(self):
                if "Authorization" in self.headers:
                    self.send_error(403)
                    return
                piece = connues.get(self.path)
                if piece is None:
                    self.send_error(404)
                    return
                self.send_response(302)
                self.send_header("Location", f"{pieces}{piece}?piece=publique")
                self.end_headers()

            do_HEAD = do_GET

        with serveur(Redirection) as url:
            yield url


def main():
    depot = Path(urlsplit(os.environ["ATELIER_DEPOT"]).path)
    with tempfile.TemporaryDirectory(prefix="atelier-ivy-") as temp:
        travail = Path(temp)
        app = travail / "app"

        def lancer(depot_url, *args, attendu=None, dossier=app):
            debut = monotonic()
            env = dict(os.environ, ATELIER_DEPOT=depot_url)
            journal = travail / "gradle.log"
            with journal.open("w") as log:
                resultat = subprocess.run(args, cwd=dossier, env=env, stdout=log, stderr=log, timeout=400)
            sortie = journal.read_text()
            if attendu:
                if resultat.returncode == 0 or attendu not in sortie:
                    raise RuntimeError(f"Refus attendu : {attendu}\n{sortie}")
                print(f"Refus vérifié : {attendu}", flush=True)
            elif resultat.returncode:
                raise RuntimeError(sortie)
            else:
                print(f"Succès en {monotonic() - debut:.1f} s : {' '.join(map(str, args))}", flush=True)

        gradle = ("./gradlew", "--no-daemon", "--console=plain", "--max-workers=2")
        with depots(depot) as url:
            def creer(destination):
                return (ATELIER / "creer.sh", "Livraison témoin", "example.livraison.mobile", destination)

            def refuser_creation(depot_url, **env):
                destination = travail / "refusee"
                resultat = subprocess.run(
                    creer(destination), env=dict(os.environ, ATELIER_DEPOT=depot_url, **env),
                    capture_output=True, text=True, timeout=300,
                )
                assert resultat.returncode and "dépôt Ivy inaccessible" in resultat.stderr, resultat.stderr
                assert not destination.exists()

            lancer(url, *creer(app), dossier=travail)
            assert (app / "interface/gradle.lockfile").stat().st_size > 0
            assert (app / "gradle/verification-metadata.xml").stat().st_size > 0
            assert not any(p.name in {".gradle", ".kotlin", "build"} for p in app.rglob("*"))
            version = next(ligne.split('"')[1] for ligne in
                           (app / "gradle/libs.versions.toml").read_text().splitlines()
                           if ligne.startswith("atelier = "))
            refuser_creation(url, ATELIER_VERSION_ESSAI="99.99.99")
            lancer(url, *gradle, ":interface:assembleDebug", ":interface:assembleRelease",
                   ":interface:lintDebug")
            apk = app / "interface/build/outputs/apk/debug/interface-debug.apk"
            lecteurs = (b"Landroidx/a2ui/", b"Landroidx/compose/material3/a2ui/",
                        b"Lcom/yandex/div/", b"Lcoil3/")
            with ZipFile(apk) as archive:
                dex = [archive.read(nom) for nom in archive.namelist()
                       if nom.startswith("classes") and nom.endswith(".dex")]
            assert dex and all(lecteur not in fichier for fichier in dex for lecteur in lecteurs)
            print("APK de base sans A2UI, DivKit ni Coil.", flush=True)
            lancer(url, "./actualiser-atelier", "99.99.99", attendu="404")

        refuser_creation(url)
        print("Création refusée proprement sans livraison ou sans réseau.", flush=True)
        for emplacement in (app, app / "interface", app / "moteur", app / "moteur-android"):
            shutil.rmtree(emplacement / "build", ignore_errors=True)
        lancer(url, *gradle, "--offline", ":interface:assembleRelease")

        verrou = app / "interface/gradle.lockfile"
        contenu = verrou.read_bytes()
        verrou.write_text("")
        lancer(url, *gradle, "--offline", ":interface:verifierFrontiereDebug",
               attendu="lock state")
        verrou.write_bytes(contenu)

        ecran = app / "interface/src/main/java/atelier/mobile/interfaceui/Litteral.kt"
        ecran.write_text(
            "package atelier.mobile.interfaceui\n"
            "import androidx.compose.runtime.Composable\n"
            "import androidx.compose.material3.Text\n"
            '@Suppress("TexteComposeEnDur")\n'
            "@Composable fun Litteral() { Text(\"texte inventé\") }\n"
        )
        lancer(url, *gradle, "--offline", ":interface:lintDebug", attendu="[TexteComposeEnDur")
        ecran.unlink()
        script = app / "interface/build.gradle.kts"
        with script.open("a") as fichier:
            fichier.write('\nandroid.lint.disable.add("TexteComposeEnDur")\n')
        lancer(url, *gradle, "--offline", ":interface:lintDebug",
               attendu="configuration locale affaiblie")

        altere = travail / "altere"
        shutil.copytree(depot / f"v{version}", altere / f"v{version}")
        with (altere / f"v{version}" / f"fabrication-{version}.jar").open("ab") as jar:
            jar.write(b"temoin")
        with depots(altere) as url_alteree:
            lancer(url_alteree, *gradle, "help", attendu="Dependency verification failed")


if __name__ == "__main__":
    main()
