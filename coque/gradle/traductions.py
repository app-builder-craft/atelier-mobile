"""Contrôle la référence au français, à côté de chaque traduction Android."""
from hashlib import sha256
from pathlib import Path
import re
import sys
from xml.etree import ElementTree as xml


def ressources(dossier):
    for fichier in sorted(dossier.glob("*.xml")):
        racine = xml.parse(fichier, xml.XMLParser(target=xml.TreeBuilder(insert_comments=True)))
        for texte in racine.getroot():
            if texte.tag in {"string", "plurals", "string-array"}:
                if texte.get("name") != "langue_affichee" and texte.get("translatable") != "false":
                    yield fichier, (texte.tag, texte.attrib["name"]), texte


def sources(res):
    return {
        cle: sha256(xml.canonicalize(xml.tostring(texte), strip_text=True).encode()).hexdigest()
        for _, cle, texte in ressources(res / "values")
    }


def verifier(res):
    attendu = sources(res)
    erreurs = []
    for dossier in sorted(res.glob("values-*")):
        if not re.match(r"values-(?:[a-z]{2}(?:-|$)|b\+)", dossier.name):
            continue
        for fichier, cle, texte in ressources(dossier):
            if cle not in attendu:
                continue
            empreinte = f'based_on: {attendu[cle]}'
            if not any(e.tag is xml.Comment and e.text.strip() == empreinte for e in texte):
                erreurs.append(f"{fichier}: {cle[1]} à revoir · <!-- {empreinte} -->")
    return erreurs


if __name__ == "__main__":
    erreurs = verifier(Path(sys.argv[1]))
    if erreurs:
        sys.exit("\n".join(erreurs))
