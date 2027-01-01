"""Prépare les pièces Gradle et le fichier de vérification d’une livraison."""
import hashlib
from pathlib import Path
import shutil
import sys
import xml.etree.ElementTree as xml

GROUPE = "io.github.app-builder-craft"
PLUGIN = f"{GROUPE}.fabrication"
MODULES = {
    "socle": "jar",
    "android": "aar",
    "pages-a2ui": "aar",
    "pages-divkit": "aar",
    "fabrication": "jar",
    "regles-lint": "jar",
}


def preparer(version, pieces, marqueur, sortie):
    sortie.mkdir()
    sources = pieces.joinpath(*GROUPE.split("."))
    verification = xml.Element("verification-metadata", {
        "xmlns": "https://schema.gradle.org/dependency-verification",
    })
    configuration = xml.SubElement(verification, "configuration")
    xml.SubElement(configuration, "verify-metadata").text = "true"
    xml.SubElement(configuration, "verify-signatures").text = "false"
    confiance = xml.SubElement(configuration, "trusted-artifacts")
    # Le verrou contrôle les versions tierces. Ce manifeste scelle les pièces de l’atelier.
    xml.SubElement(confiance, "trust", group=r"(?!io\.github\.app-builder-craft(?:\.|$)).+",
                   regex="true", reason="Empreintes des seuls composants de l’atelier")
    composants = xml.SubElement(verification, "components")

    def composant(groupe, nom):
        return xml.SubElement(composants, "component", group=groupe, name=nom, version=version)

    def copier(fichier, parent, nom, nom_gradle):
        cible = sortie / nom
        shutil.copyfile(fichier, cible)
        artifact = xml.SubElement(parent, "artifact", name=nom_gradle)
        xml.SubElement(artifact, "sha256", value=empreinte(cible))

    for module, extension in MODULES.items():
        parent = composant(GROUPE, module)
        for suffixe in (f".{extension}", ".module", "-sources.jar"):
            nom = f"{module}-{version}{suffixe}"
            copier(sources / module / version / nom, parent, nom, nom)
    module = f"{PLUGIN}.gradle.plugin"
    copier(marqueur, composant(PLUGIN, module), f"{module}-{version}.ivy.xml", f"ivy-{version}.xml")

    xml.indent(verification, space="   ")
    xml.ElementTree(verification).write(
        sortie / "verification-metadata.xml", encoding="UTF-8", xml_declaration=True
    )
    (sortie / "SHA256SUMS").write_text(
        "".join(f"{empreinte(fichier)}  {fichier.name}\n" for fichier in sorted(sortie.iterdir()))
    )


def empreinte(fichier):
    return hashlib.sha256(fichier.read_bytes()).hexdigest()


if __name__ == "__main__":
    version, *chemins = sys.argv[1:]
    preparer(version, *map(Path, chemins))
