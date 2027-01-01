"""Exige l’exécution du témoin de visibilité de chaque écran déclaré."""
from pathlib import Path
import re
import sys
from xml.etree import ElementTree

rapports = list(Path("interface/build/reports/coverage/test/debug").glob("*.xml"))
if len(rapports) != 1:
    sys.exit("Rapport JaCoCo debug absent ou ambigu. Relancez ./verifier.")

methodes = {}
for paquet in ElementTree.parse(rapports[0]).getroot().findall(".//package"):
    for classe in paquet.findall("class"):
        fichier = (paquet.attrib["name"], classe.get("sourcefilename"))
        for methode in classe.findall("method"):
            compteur = methode.find("counter[@type='METHOD']")
            if methode.get("desc") == "()Ljava/lang/String;" and compteur is not None:
                ligne = int(methode.get("line", 0))
                methodes.setdefault((*fichier, ligne), []).append(int(compteur.attrib["covered"]))

erreurs = []
nombre = 0
for source in sorted(Path("interface/src/main").rglob("*.kt")):
    texte = source.read_text(encoding="utf-8")
    paquet = re.search(r"(?m)^\s*package\s+([\w.]+)", texte)
    nom_paquet = paquet[1].replace(".", "/") if paquet else ""
    for appel in re.finditer(r'\.ecran\s*\{\s*"([^"\n]+)"\s*\}', texte):
        nombre += 1
        debut = texte.count("\n", 0, appel.start()) + 1
        fin = texte.count("\n", 0, appel.end()) + 1
        executions = [etat for ligne in range(debut, fin + 1)
                      for etat in methodes.get((nom_paquet, source.name, ligne), [])]
        parcours = Path("interface/src/essais/kotlin", nom_paquet, source.stem + "ParcoursTest.kt")
        if executions != [1]:
            erreurs.append(f'{source}:{debut} — écran « {appel[1]} » : affichage non attesté. '
                           f'Écrivez ou complétez le parcours dans {parcours}.')
if nombre == 0:
    erreurs.append("Aucun écran déclaré. Posez Modifier.ecran { \"Nom\" } sur la racine affichée.")
if erreurs:
    sys.exit("\n".join(erreurs))
print(f"Écrans affichés par les essais : {nombre}.")
