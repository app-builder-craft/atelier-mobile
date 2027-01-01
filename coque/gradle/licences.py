"""Retient les bibliothèques dont l’éditeur déclare une licence acceptée dans son POM.

deps.dev ne connaît pas toujours une version récente, et range sous « non-standard » la
licence des bibliothèques officielles de Google : notifications, carte, position, connexion.
Gradle a déjà téléchargé le POM.
"""
import os
from pathlib import Path
import re
import sys
from xml.etree import ElementTree as xml

CACHE = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle") / "caches/modules-2/files-2.1"
ACCEPTEE = re.compile(
    r"(the )?(apache( software)?( license)?,? ?-?(version )?v?2(\.0)?( license)?"
    r"|mit( license)?|isc( license)?|(new |simplified )?bsd[- ][23]-clause( license)?)"
    r"|android software development kit license",
    re.IGNORECASE,
)


def licences(groupe, module, version):
    """Maven hérite les licences du POM parent quand le module n’en déclare pas."""
    for _ in range(8):
        pom = next((CACHE / groupe / module / version).glob("*/*.pom"), None)
        if pom is None:
            return []
        racine = xml.parse(pom).getroot()
        noms = [(nom.text or "").strip() for nom in racine.iterfind("{*}licenses/{*}license/{*}name")]
        parent = racine.find("{*}parent")
        if noms or parent is None:
            return noms
        groupe, module, version = (
            parent.findtext("{*}" + cle, "").strip() for cle in ("groupId", "artifactId", "version")
        )
    return []


for ligne in sys.stdin:
    noms = licences(*ligne.strip().split(":"))
    if noms and all(ACCEPTEE.fullmatch(nom) for nom in noms):
        print(ligne.strip())
