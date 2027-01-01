"""L’application n’est pas sollicitée pour les versions que le moteur publié fixe déjà."""
from pathlib import Path
import re

ATELIER = Path(__file__).resolve().parents[2]


def scripts(dossier):
    return "".join(f.read_text() for f in (ATELIER / dossier).rglob("*.kt*") if "build" not in f.parts)


def moteur_seul(catalogue, application, moteur):
    """Modules employés par le moteur, dont aucune version n’est partagée avec l’application."""
    def employe(nom, source):
        return f"libs.{nom.replace('-', '.')}" in source or f'"{nom}"' in source

    # Une version écrite sur la ligne n’appartient qu’à ce module.
    libs = {nom: (module, reference or module) for nom, module, reference in re.findall(
        r'^([\w-]+) = { module = "([^"]+)", version(?:\.ref = "([^"]+)"| = "[^"]+") }$', catalogue, re.M)}
    # Le plugin lit forbidden-apis dans le catalogue de l’application : elle peut le mettre à jour.
    seuls = {nom for nom in libs if employe(nom, moteur) and not employe(nom, application)
             and f'findLibrary("{nom}")' not in moteur}
    partagees = {version for nom, (_, version) in libs.items() if nom not in seuls}
    return {module for nom, (module, version) in libs.items() if nom in seuls and version not in partagees}


def main():
    catalogue = (ATELIER / "coque/gradle/libs.versions.toml").read_text()
    reglage = (ATELIER / "coque/.github/dependabot.yml").read_text()
    ignores = set(re.findall(r'- dependency-name: "([^"]+)"', reglage))
    attendus = moteur_seul(catalogue, scripts("coque"), scripts("publication"))
    assert attendus, "Aucune version propre au moteur : la lecture du catalogue a changé."
    assert ignores == attendus, (
        f"À ignorer : {sorted(attendus - ignores)}. À ne plus ignorer : {sorted(ignores - attendus)}."
    )
    print(f"Dependabot : {len(ignores)} versions du moteur laissées à l’atelier.")


if __name__ == "__main__":
    main()
