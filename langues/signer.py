"""Rattache les traductions livrées par l’atelier à leurs sources."""
from pathlib import Path
import sys
from xml.etree import ElementTree as xml

projet = Path(sys.argv[1])
sys.path.insert(0, str(projet / "gradle"))
from traductions import ressources, sources

res = projet / "interface/src/main/res"
attendu = sources(res)
for dossier in res.glob("values-*"):
    fichiers = {fichier for fichier, _, _ in ressources(dossier)}
    for fichier in fichiers:
        arbre = xml.parse(fichier)
        for texte in arbre.getroot():
            cle = (texte.tag, texte.get("name"))
            if cle in attendu:
                texte.append(xml.Comment(f" based_on: {attendu[cle]} "))
        arbre.write(fichier, encoding="utf-8", xml_declaration=True)
