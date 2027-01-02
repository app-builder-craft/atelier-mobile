"""Contrôle la référence au français, à côté de chaque traduction Android."""
from hashlib import sha256
from pathlib import Path
import re
import sys
from xml.etree import ElementTree as xml


def ressources(dossier):
    for fichier in sorted(dossier.glob("*.xml")):
        arbre = xml.parse(fichier, xml.XMLParser(target=xml.TreeBuilder(insert_comments=True)))
        textes = {
            (texte.tag, texte.attrib["name"]): texte for texte in arbre.getroot()
            if texte.tag in {"string", "plurals", "string-array"}
            and texte.get("name") != "langue_affichee" and texte.get("translatable") != "false"
        }
        yield fichier, arbre, textes


def verifier(res, initialiser):
    sources = {
        cle: sha256(xml.canonicalize(xml.tostring(texte), strip_text=True).encode()).hexdigest()
        for _, _, textes in ressources(res / "values") for cle, texte in textes.items()
    }
    erreurs = []
    for dossier in sorted(res.glob("values-*")):
        if not re.match(r"values-(?:[a-z]{2}(?:-|$)|b\+)", dossier.name):
            continue
        for fichier, arbre, textes in ressources(dossier):
            for cle in textes.keys() & sources.keys():
                texte = textes[cle]
                empreinte = f'based_on: {sources[cle]}'
                if initialiser:
                    texte.append(xml.Comment(f" {empreinte} "))
                elif not any(e.tag is xml.Comment and e.text.strip() == empreinte for e in texte):
                    erreurs.append(f"{fichier}: {cle[1]} à revoir · <!-- {empreinte} -->")
            if initialiser and textes:
                arbre.write(fichier, encoding="utf-8", xml_declaration=True)
    return sorted(erreurs)


if __name__ == "__main__":
    erreurs = verifier(Path(sys.argv[1]), sys.argv[2:] == ["--initialiser"])
    if erreurs:
        sys.exit("\n".join(erreurs))
