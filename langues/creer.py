from pathlib import Path
import re
import shutil
import sys
from xml.etree import ElementTree as xml

atelier, projet = map(Path, sys.argv[1:3])
langues = sys.argv[3].split(",") if sys.argv[3] else []
balise = re.compile(r"[a-z]{2,3}(?:-[A-Z][a-z]{3})?(?:-(?:[A-Z]{2}|[0-9]{3}))?")
if any(not balise.fullmatch(langue) or langue == "fr" for langue in langues):
    sys.exit("Langues cibles invalides. Exemples : en, pt-BR, zh-Hant. Le français est la source.")
if len(langues) != len(set(langues)):
    sys.exit("Chaque langue cible doit être unique.")

res = projet / "interface/src/main/res"
for langue in langues:
    qualificatif = langue if len(langue) == 2 else "b+" + langue.replace("-", "+")
    dossier = res / f"values-{qualificatif}"
    dossier.mkdir()
    fichier = dossier / "strings.xml"
    modele = atelier / "langues" / f"{langue}.xml"
    if modele.is_file():
        shutil.copyfile(modele, fichier)
    else:
        racine = xml.Element("resources")
        xml.SubElement(racine, "string", name="app_name", formatted="false").text = "Coque mobile"
        xml.SubElement(racine, "string", name="langue_affichee").text = langue
        xml.ElementTree(racine).write(fichier, encoding="utf-8", xml_declaration=True)
