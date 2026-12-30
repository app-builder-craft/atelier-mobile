import copy
import json
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch


ESSAI = Path(__file__).resolve().parent
SCRIPT = ESSAI.parent.parent / "coque/suivre-service"


class SuivreService(unittest.TestCase):
    def setUp(self):
        travail = tempfile.TemporaryDirectory()
        self.addCleanup(travail.cleanup)
        self.projet = Path(travail.name) / "Projet commun"
        self.racine = self.projet / "Appli Android"
        self.contrats = self.racine / "moteur/contrats"
        self.contrats.mkdir(parents=True)
        self.avant = self.contrats / "luth.json"
        shutil.copyfile(ESSAI / "contrats/luth.json", self.avant)
        self.base = json.loads(self.avant.read_bytes())
        self.apres = self.racine / "candidat.json"
        self.commande = self.racine / SCRIPT.name
        shutil.copy2(SCRIPT, self.commande)
        self.source = self.racine / "interface/src/main/kotlin"
        self.source.mkdir(parents=True)
        self.ecran = self.source / "Ecran.kt"
        self.ecran.write_text(
            """import atelier.mobile.moteur.Service as Atelier
import atelier.mobile.moteur.Droit as Autorisation
suspend fun afficher(api: Atelier) {
    api.chercher(null, 1)
    val action = api::consulter
    api.peut(Autorisation.CATALOGUE_MODIFIER)
}
""",
            encoding="utf-8",
        )
        (self.source / "Autre.kt").write_text(
            """suspend fun autre(autre: Autre) {
    // service.supprimer("bidon")
    val exemple = "service.supprimer()"
    autre.supprimer()
}
""",
            encoding="utf-8",
        )

    def lancer(self, doc, *options, attendu=0):
        self.apres.write_text(json.dumps(doc), encoding="utf-8")
        resultat = subprocess.run(
            [str(self.commande), *options, "luth", str(self.apres)],
            cwd=self.source, capture_output=True, text=True, check=False,
        )
        self.assertEqual(resultat.returncode, attendu, resultat.stderr)
        return resultat.stdout

    def operation(self, doc, nom):
        return next(op for op in doc["operations"] if op["id"] == nom)

    def modele(self, doc, nom):
        return next(modele for modele in doc["models"] if modele["id"] == nom)

    def test_documentation_et_ordre_sont_silencieux(self):
        doc = copy.deepcopy(self.base)
        for op in doc["operations"]:
            op["description"] = "Nouvelle description"
            op["evidence"][0]["locator"] = "#/documentation/oneOf/pages"
            op["responses"].reverse()
        doc["operations"].reverse()
        doc["models"].reverse()
        self.assertEqual(self.lancer(doc), "Aucun changement fonctionnel.\n")

    def test_ordre_des_arguments_positionnels(self):
        doc = copy.deepcopy(self.base)
        self.modele(doc, "instrument")["fields"].reverse()
        self.operation(doc, "chercher")["request"]["parameters"].reverse()
        resultat = self.lancer(doc)
        self.assertIn("chercher — réponse / instrument / champ / ordre des arguments", resultat)
        self.assertIn("chercher — requête / paramètre / ordre des arguments", resultat)

    def test_pertes_et_effets_sans_erreur_de_types(self):
        doc = copy.deepcopy(self.base)
        op = self.operation(doc, "modifier")
        op["access"]["permissions"] = ["/catalogue#Modifier"]
        next(r for r in op["responses"] if r["status"] == 403)["status"] = 409
        self.operation(doc, "chercher")["id"] = "rechercher"
        self.modele(doc, "saisie-instrument")["fields"].append({
            "name": "origine", "required": True, "nullable": False,
            "type": {"kind": "primitive", "name": "string"},
        })
        self.modele(doc, "instrument")["fields"][0]["allowed_values"] = ["Cordes", "Vents"]
        doc["operations"] = [op for op in doc["operations"] if op["id"] not in {"consulter", "supprimer"}]
        resultat = self.lancer(doc)
        self.assertLess(resultat.index("droit retiré"), resultat.index("Ruptures de contrat"))
        self.assertIn("consulter — opération retirée", resultat)
        self.assertIn("chercher → rechercher — opération renommée", resultat)
        self.assertIn("champ / origine obligatoire ajouté", resultat)
        self.assertIn("HTTP 403 — refus retiré", resultat)
        self.assertIn("HTTP 409 — refus ajouté", resultat)
        self.assertIn("réponse / instrument / champ / famille / valeurs", resultat)
        self.assertIn("Ecran.kt", resultat)
        self.assertNotIn("Autre.kt", resultat)
        self.assertTrue(resultat.splitlines()[-1].startswith("Sans référence repérée"))
        self.assertIn("supprimer", resultat.splitlines()[-1])
        self.assertEqual(self.avant.read_bytes(), (ESSAI / "contrats/luth.json").read_bytes())
        self.assertIn("supprimer — opération retirée", self.lancer(doc, "--tout"))

    def test_absence_et_valeur_dans_un_modele_transitif(self):
        base = copy.deepcopy(self.base)
        self.modele(base, "instrument")["fields"][0]["allowed_values"] = ["Cordes", "Vents"]
        self.avant.write_text(json.dumps(base), encoding="utf-8")
        doc = copy.deepcopy(base)
        famille = self.modele(doc, "instrument")["fields"][0]
        famille["allowed_values"].append("Percussions")
        famille["required"] = False
        (self.source / "Vue.kt").write_text(
            """import atelier.mobile.moteur.Instrument
data class Vue(val instrument: Instrument)
""", encoding="utf-8",
        )
        (self.source / "Fiche.kt").write_text(
            "fun libelle(vue: Vue) = vue.instrument.famille", encoding="utf-8"
        )
        resultat = self.lancer(doc)
        self.assertIn("chercher — réponse / instrument / champ / famille peut être absent", resultat)
        self.assertIn('valeurs — ajout ["Percussions"]', resultat)
        self.assertIn("Fiche.kt", resultat)

    def test_champ_de_requete_devenu_obligatoire(self):
        base = copy.deepcopy(self.base)
        self.modele(base, "saisie-instrument")["fields"].append({
            "name": "origine", "required": False, "nullable": False,
            "type": {"kind": "primitive", "name": "string"},
        })
        self.avant.write_text(json.dumps(base), encoding="utf-8")
        doc = copy.deepcopy(base)
        self.modele(doc, "saisie-instrument")["fields"][-1]["required"] = True
        resultat = self.lancer(doc)
        self.assertIn("Ruptures de contrat", resultat)
        self.assertIn("modifier — requête / saisie-instrument / champ / origine devient obligatoire", resultat)

    def test_reference_implicite_de_session(self):
        shutil.copyfile(ESSAI / "session.json", self.contrats.parent / "session.json")
        doc = copy.deepcopy(self.base)
        self.operation(doc, "profil")["method"] = "POST"
        self.ecran.write_text("suspend fun reprendre(api: Service) { api.actualiserSession() }", encoding="utf-8")
        resultat = self.lancer(doc)
        self.assertIn("profil — méthode", resultat)
        self.assertIn("Ecran.kt, moteur/session.json", resultat)

    def test_operation_homonyme_dans_un_autre_service(self):
        shutil.copyfile(self.avant, self.contrats / "autre.json")
        self.ecran.write_text(
            """import atelier.mobile.moteur.Service
suspend fun afficher(api: Service) { api.autre.consulter("bidon") }
""", encoding="utf-8",
        )
        doc = copy.deepcopy(self.base)
        self.operation(doc, "consulter")["path"] = "/une-fiche"
        self.assertIn("Sans référence repérée", self.lancer(doc))
        self.ecran.write_text(self.ecran.read_text().replace(".autre.", ".luth?."), encoding="utf-8")
        self.assertIn("Ecran.kt", self.lancer(doc))

    def test_adoption_explicite_atomique_et_limitee_au_contrat(self):
        doc = copy.deepcopy(self.base)
        doc["operations"].pop()
        avant = self.avant.stat()
        ecran = self.ecran.read_bytes()
        self.lancer(doc)
        self.assertEqual(self.avant.stat().st_ino, avant.st_ino)
        self.assertEqual(self.avant.stat().st_mtime_ns, avant.st_mtime_ns)
        self.assertEqual(json.loads(self.avant.read_bytes()), self.base)
        self.lancer(doc, "--adopter")
        self.assertNotEqual(self.avant.stat().st_ino, avant.st_ino)
        self.assertEqual(self.avant.stat().st_mode, avant.st_mode)
        self.assertEqual(self.avant.read_bytes(), self.apres.read_bytes())
        self.assertEqual(self.ecran.read_bytes(), ecran)
        self.assertEqual(list(self.contrats.iterdir()), [self.avant])
        for mauvais in ({"openapi": "3.1.0"}, self.base | {"contract": {"id": "autre"}}):
            self.lancer(mauvais, "--adopter", attendu=2)
            self.assertEqual(json.loads(self.avant.read_bytes()), doc)

    def test_ignore_les_voisins_et_les_liens(self):
        voisin = self.projet / "Backend"
        sources = voisin / "src"
        sources.mkdir(parents=True)
        (sources / "Voisin.kt").write_text("suspend fun lire(api: Service) { api.supprimer(1) }")
        lien = self.racine / "module"
        lien.mkdir()
        (lien / "src").symlink_to(sources, target_is_directory=True)
        contrat = voisin / "luth.json"
        contrat.write_bytes(self.avant.read_bytes())
        doc = copy.deepcopy(self.base)
        doc["operations"] = [op for op in doc["operations"] if op["id"] != "supprimer"]
        rapport = self.lancer(doc)
        self.assertIn("Sans référence repérée", rapport)
        self.assertNotIn("Voisin.kt", rapport)
        self.lancer(doc, "--adopter")
        self.assertEqual(json.loads(contrat.read_bytes()), self.base)

        self.avant.unlink()
        self.avant.symlink_to(contrat)
        self.lancer(doc, "--adopter", attendu=2)
        self.assertTrue(self.avant.is_symlink())
        self.assertEqual(json.loads(contrat.read_bytes()), self.base)

        self.avant.unlink()
        shutil.rmtree(self.contrats)
        self.contrats.symlink_to(voisin, target_is_directory=True)
        self.lancer(doc, "--adopter", attendu=2)
        self.assertEqual(json.loads(contrat.read_bytes()), self.base)

    def test_session_liee_hors_de_l_application(self):
        voisin = self.projet / "session.json"
        shutil.copyfile(ESSAI / "session.json", voisin)
        (self.contrats.parent / "session.json").symlink_to(voisin)
        doc = copy.deepcopy(self.base)
        self.operation(doc, "profil")["method"] = "POST"
        self.assertIn("Sans référence repérée", self.lancer(doc))

    def test_echec_du_remplacement(self):
        mod = runpy.run_path(str(self.commande))
        with patch("os.replace", side_effect=OSError("Échec simulé")):
            with self.assertRaisesRegex(OSError, "Échec simulé"):
                mod["adopter"](self.avant, b"autre contenu")
        self.assertEqual(json.loads(self.avant.read_bytes()), self.base)
        self.assertEqual(list(self.contrats.iterdir()), [self.avant])


if __name__ == "__main__":
    unittest.main()
