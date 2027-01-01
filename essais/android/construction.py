"""Fabrique et signe les deux variantes du témoin dans une coque jetable."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
from zipfile import ZipFile

ESSAI = Path(__file__).resolve().parent
ATELIER = ESSAI.parent.parent
PAQUET = "example.temoin.android"
INTERFACE_UI = "java/atelier/mobile/interfaceui"


def lancer(*args, delai=30, **kw):
    return subprocess.run(args, check=True, timeout=delai, **kw)


def certificats(travail):
    ca, ca_cle = travail / "ca.pem", travail / "ca.key"
    cert, cle = travail / "serveur.pem", travail / "serveur.key"
    csr, ext = travail / "serveur.csr", travail / "extensions"
    ext.write_text("subjectAltName=IP:127.0.0.1\nextendedKeyUsage=serverAuth\n")
    with (travail / "certificats.log").open("w") as log:
        def openssl(*args):
            lancer("openssl", *args, stdout=log, stderr=log)
        openssl("req", "-new", "-x509", "-nodes", "-newkey", "rsa:2048",
                "-subj", "/CN=CA fictive M3b", "-days", "2", "-keyout", ca_cle, "-out", ca)
        openssl("req", "-new", "-nodes", "-newkey", "rsa:2048",
                "-subj", "/CN=127.0.0.1", "-keyout", cle, "-out", csr)
        openssl("x509", "-req", "-in", csr, "-CA", ca, "-CAkey", ca_cle,
                "-CAcreateserial", "-days", "2", "-extfile", ext, "-out", cert)
    return ca, cert, cle


def preparer(travail, ca, port_tls):
    projet = travail / "coque"
    lancer(ATELIER / "creer.sh", "Moteur Android témoin", PAQUET, projet)
    sources = projet / "interface/src/main" / INTERFACE_UI
    (sources / "ActivitePrincipale.kt").unlink()
    shutil.copy(ESSAI / "Temoin.kt", sources / "ActiviteRaccord.kt")
    manifeste = projet / "interface/src/main/AndroidManifest.xml"
    manifeste.write_text(manifeste.read_text().replace(
        ".ActivitePrincipale", ".ActiviteRaccord",
    ))
    sondes = projet / "moteur-android/sondes"
    sondes.mkdir()
    shutil.copy(ESSAI / "Sondes.kt", sondes)
    with (projet / "moteur-android/build.gradle.kts").open("a") as script:
        script.write(
            '\nandroidComponents.onVariants { it.sources.kotlin?.addStaticSourceDirectory("sondes") }\n'
        )
    port = ESSAI.parent / "moteur/port"
    contrat = json.loads((port / "contrats/port.json").read_text())
    contrat["services"][0]["base_urls"][0]["url"] = f"https://127.0.0.1:{port_tls}/"
    entree = next(op for op in contrat["operations"] if op["id"] == "entrer")
    modele_session = next(m for m in contrat["models"] if m["id"] == "session")
    contrat["models"].append(dict(modele_session, id="profil", fields=[
        champ for champ in modele_session["fields"] if champ["name"] != "jeton"
    ]))
    succes = entree["responses"][0]
    contrat["operations"].append(dict(
        entree, id="session-courante", method="GET", path="/session-courante",
        access=next(op["access"] for op in contrat["operations"] if op["id"] == "parcourir"),
        request={"parameters": []}, responses=[dict(succes, body=dict(succes["body"], model_id="profil"))],
    ))
    verger = json.loads((ESSAI.parent / "moteur/verger/contrats/verger.json").read_text())
    modele = next(m for m in verger["models"] if m["id"] == "fichier-brut")
    fichier = next(op for op in verger["operations"] if op["id"] == "telecharger")
    contrat["models"].append(modele)
    contrat["operations"].append(dict(
        contrat["operations"][-1], id="telecharger", path="/edition", responses=fichier["responses"],
    ))
    destination = projet / "moteur/contrats"
    destination.mkdir()
    (destination / "port.json").write_text(json.dumps(contrat))
    session = json.loads((port / "session.json").read_text())
    session["refresh"] = {"operation_ref": {"operation_id": "session-courante"}}
    # Confiance limitée au certificat éphémère, dans la copie jetable.
    ressources = projet / "interface/src/main/res"
    (ressources / "raw").mkdir()
    shutil.copy(ca, ressources / "raw/temoin_ca.pem")
    politique = ressources / "xml/securite_reseau.xml"
    politique.write_text(politique.read_text().replace(
        '<base-config cleartextTrafficPermitted="false" />',
        '<base-config cleartextTrafficPermitted="false"><trust-anchors>'
        '<certificates src="@raw/temoin_ca" /></trust-anchors></base-config>',
    ))
    return projet, session


def monter_temoin_interface(projet):
    debug = projet / "interface/src/debug"
    sources = debug / INTERFACE_UI
    sources.mkdir(parents=True, exist_ok=True)
    modele = ATELIER / "coque/interface/src/main" / INTERFACE_UI
    shutil.copy(modele / "ActivitePrincipale.kt", sources)
    (debug / "AndroidManifest.xml").write_text(
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <application><activity android:name=".ActivitePrincipale" android:exported="false"'
        ' android:theme="@style/Theme.Coque.Demarrage" /></application>\n'
        '</manifest>\n',
    )
    essais = projet / "interface/src/essais/kotlin/atelier/mobile/interfaceui"
    essais.mkdir(parents=True)
    shutil.copy(ESSAI.parent / "interface/ParcoursTemoinTest.kt", essais)


def compiler(travail, projet, session, port_http, sdk, avec_temoin_interface=False):
    debut = time.monotonic()
    mode = session["stockage"]
    (projet / "moteur/session.json").write_text(json.dumps(session))
    journal = travail / f"gradle-{mode}.log"
    arguments = [
        ":interface:testDebugUnitTest", ":interface:testReleaseUnitTest",
        ":interface:assembleDebug", ":interface:assembleRelease",
    ]
    if avec_temoin_interface:
        monter_temoin_interface(projet)
        arguments.append(":interface:assembleDebugAndroidTest")
    if os.getenv("M3B_HORS_LIGNE") == "1":
        arguments.append("--offline")
    with journal.open("w") as log:
        try:
            if not (projet / "gradle/verification-metadata.xml").exists():
                lancer(ATELIER / "essais/livraison/preparer", projet, stdout=log, stderr=log,
                       delai=300)
            lancer(projet / "gradlew", "--no-daemon", "--max-workers=2", "--console=plain",
                   "-Pkotlin.compiler.execution.strategy=in-process", "--build-cache",
                   f"-PadresseLocale.port=http://127.0.0.1:{port_http}", *arguments,
                   cwd=projet, stdout=log, stderr=log, delai=540)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            print(journal.read_text()[-12000:], flush=True)
            raise
    variantes = {}
    for variante, nom in (("debug", "interface-debug.apk"), ("release", "interface-release-unsigned.apk")):
        source = projet / "interface/build/outputs/apk" / variante / nom
        destination = travail / f"{mode}-{variante}.apk"
        with ZipFile(source) as apk:
            assert any("securite_reseau_locale" in nom for nom in apk.namelist()) == (variante == "debug")
        if variante == "debug":
            shutil.copy(source, destination)
        else:
            lancer(sdk / "build-tools/37.0.0/apksigner", "sign", "--ks", travail / "temoin.jks",
                   "--ks-pass", "pass:temoin-m3b", "--out", destination, source)
        variantes[variante] = destination
        print(f"{destination.name} : {destination.stat().st_size} octets", flush=True)
    print(f"Construction {mode} : {time.monotonic()-debut:.1f} s", flush=True)
    return variantes
