#!/usr/bin/env perl
use strict;
use warnings;
use utf8;
use open qw(:std :encoding(UTF-8));
use File::Path qw(make_path);

my ($service, $atelier) = @ARGV;
my $serviceKt = "build/generated/moteur/Service.kt";
my $client = "build/generated/moteur/verger/Client.kt";
my $fil = "src/service/kotlin/atelier/mobile/moteur/Fil.kt";
my $echange = "src/service/kotlin/atelier/mobile/moteur/Echange.kt";
my $series = "src/service/kotlin/atelier/mobile/moteur/Series.kt";
my $connexion = "src/service/kotlin/atelier/mobile/moteur/Connexion.kt";
my $types = "src/service/kotlin/atelier/mobile/moteur/ResultatAppel.kt";
my $conservation = "src/service/kotlin/atelier/mobile/moteur/Conservation.kt";
my $android = "$atelier/../../publication/android/src/main/kotlin/atelier/mobile/android";
my $transport = "$android/Transport.kt";
my $contenus = "$android/Contenus.kt";
my %sources = map { $_ => lire($_) } (
    $serviceKt,
    glob("build/generated/moteur/*/*.kt"),
    glob("src/service/kotlin/atelier/mobile/moteur/*.kt"),
    "$atelier/Assertions.kt",
    glob("$atelier/$service/*.kt"),
    ($service eq "port" ? ($transport, $contenus) : ()),
);
if ($service ne "verger") {
    my $banc = "$atelier/Banc.kt";
    $sources{$banc} = lire($banc);
    $sources{$banc} =~ s/\nclass Banc \{.*\z//s or die "Banc introuvable";
} else {
    $sources{"$atelier/$service/Pilote.kt"} =~ s/\nclass Banc \{.*\z//s or die "Banc introuvable";
}
my $indice = 0;

sub lire {
    my ($fichier) = @_;
    open my $entree, '<', $fichier or die "$fichier : $!";
    local $/;
    return <$entree>;
}

sub mutant {
    my ($nom, $cas, @changements) = @_;
    my %code = %sources;
    for my $changement (@changements) {
        my ($fichier, $avant, $apres) = @$changement;
        $code{$fichier} =~ s/\Q$avant\E/$apres/g or die "$nom : injection introuvable dans $fichier : $avant";
    }
    my $paquet = "atelier.mobile.moteur.mutant" . ++$indice;
    my $dossier = "build/mutants/$indice";
    make_path($dossier);
    while (my ($fichier, $source) = each %code) {
        my ($nomFichier) = $fichier =~ m{([^/]+)$};
        $source =~ s/atelier\.mobile\.(moteur|android)/$1 eq "moteur" ? $paquet : "$paquet.android"/ge
            or die "package introuvable dans $fichier";
        my ($repertoire) = $fichier =~ m{build/generated/moteur/([^/]+)/};
        my $destination = $repertoire ? "$dossier/$repertoire" : $dossier;
        make_path($destination);
        open my $sortie, '>', "$destination/$nomFichier" or die $!;
        print {$sortie} $source;
    }
    open my $essai, '>', "$dossier/Rouge.kt" or die $!;
    print {$essai} <<"KOTLIN";
package $paquet

import kotlinx.coroutines.runBlocking
import org.junit.Test

class Rouge {
    \@Test
    fun fauteDetectee() = runBlocking {
        val echec = try {
            check(comportement("$cas") == 1)
            null
        } catch (erreur: AssertionError) {
            erreur
        }
        check(echec?.message?.startsWith("$cas :") == true) { "Faute survivante ou autre échec : $nom" }
        println("ROUGE $nom → \${echec.message}")
    }
}
KOTLIN
}

if ($service eq "lucioles") {
    mutant("verbe", "sortir/nominal",
        [$serviceKt, 'fil.appel("lucioles:sortir", "DELETE"', 'fil.appel("lucioles:sortir", "POST"']);
    mutant("droit", "reserver/sans-droit", [$serviceKt, 'setOf(Droit.STUDIO_RESERVER)', 'emptySet()']);
    mutant("motif", "reserver/autre-409", [$serviceKt, '-> Motif.COMMENCE', '-> Motif.OCCUPE']);
    mutant("menu", "session/menu-duplique", [$types, 'actions.toList()', 'actions.distinct()']);
    mutant("titre", "session/menu-duplique",
        [$types, 'val titre: String,', 'titreRecu: String,'],
        [$types, 'private val actionsRecues', 'val titre = titreRecu.take(1024)' . "\n    private val actionsRecues"]);
    mutant("succes tardif", "session/tardive",
        [$fil, 'if (generation != attendu) return@withLock false', 'if (generation != attendu && code != 200) return@withLock false'],
        [$fil, 'if (generation != attendu) return@withLock ResultatAppel.SessionFermee',
            'if (generation != attendu && statut != 200) return@withLock ResultatAppel.SessionFermee']);
    mutant("401 ancien", "session/ancien-401",
        [$fil, 'if (generation != attendu) return@withLock false', 'if (generation != attendu && code != 401) return@withLock false']);
    mutant("401 courant", "session/401", [$fil, 'code == 401 && envoi', 'code == 499 && envoi']);
    mutant("403 révoque", "session/403", [$fil, 'code == 401 && envoi', '(code == 401 || code == 403) && envoi']);
    mutant("session absente", "session/absence",
        [$fil, 'if (avant == null) return ResultatAppel.SessionFermee', ''],
        [$fil, 'avant.etapes.firstOrNull()', 'avant?.etapes?.firstOrNull()'],
        [$fil, 'if (!avant.vue.autorise(requis))', 'if (avant != null && !avant.vue.autorise(requis))']);
    mutant("session conservée au départ", "session/deconnexion-en-panne", [$fil, 'if (fermer) remplacer(null)', '']);
    mutant("corps illisible", "session/reponse-illisible", [$fil, 'ResultatAppel.HorsContrat(code)', 'ResultatAppel.Injoignable']);
    mutant("redirection", "session/redirection", [$fil, 'followRedirects = false', 'followRedirects = true']);
    mutant("annulation absorbée", "session/annulation", [$fil, "\n                throw e\n", "\n                return ResultatAppel.Injoignable\n"]);
    mutant("sortie sans échéance", "session/sortie-bornee",
        [$fil, 'withTimeoutOrNull(15_000)', 'withTimeoutOrNull(19_000)']);
    mutant("jeton Sanctum rejeté", "connexion/jeton",
        [$types, 'jeton.isNotEmpty() && jeton.none { it.isWhitespace() || it.isISOControl() }',
            'jeton.matches(Regex("[A-Za-z0-9._~+/-]+=*"))']);
    mutant("titre vide rejeté", "connexion/titre-vide",
        [$connexion, 'val libelle = texte(requireNotNull(item.pointeur(titre)))',
            'val libelle = texte(requireNotNull(item.pointeur(titre))).also { require(it.isNotBlank()) }']);
    mutant("sortie liée à l’écran", "connexion/ecran-disparu",
        [$fil, 'CoroutineScope(http.coroutineContext + Dispatchers.IO)',
            'CoroutineScope(kotlin.coroutines.coroutineContext + Dispatchers.IO)']);
    mutant("corps non déclaré refusé", "ecriture/corps-ignore",
        [$fil, '(code in 200..299 && corpsSucces(code))', 'code in 200..299'],
        [$fil, 'ResultatAppel.Succes(decoder(lue))',
            'require(corpsSucces(code) || octets.isEmpty()); ResultatAppel.Succes(decoder(lue))']);
    mutant("201 refusé", "ecriture/201",
        [$fil, 'ResultatAppel.Succes(decoder(lue))', 'require(code != 201); ResultatAppel.Succes(decoder(lue))']);
    mutant("jeton exigé au refresh", "session/refresh",
        [$connexion, '?: requireNotNull(jetonEnvoye)', '?: error("Jeton exigé")']);
    mutant("appel perdu pendant le refresh", "session/refresh",
        [$fil, 'action.actualisation && lue.ouverture?.jeton == connexion?.jeton',
            'false']);
    mutant("rotation du jeton ignorée", "session/refresh",
        [$connexion, 'valeur.pointeur(jeton)?.takeUnless { it == JsonNull }?.let(::texte)',
            'jetonEnvoye ?: valeur.pointeur(jeton)?.takeUnless { it == JsonNull }?.let(::texte)']);
    mutant("relance d’écriture", "session/coupure-ecriture",
        [$fil, 'import io.ktor.client.HttpClient', "import io.ktor.client.plugins.HttpRequestRetry\nimport io.ktor.client.HttpClient"],
        [$fil, 'expectSuccess = false', "expectSuccess = false\n        install(HttpRequestRetry) { retryOnException(maxRetries = 1); constantDelay(1, 0) }"]);
} elsif ($service eq "port") {
    mutant("appel public lié à la session", "session/lecture-publique",
        [$fil, '!fermer && (requis != null || action.ouverture || action.defi)', '!fermer']);
    mutant("droits oubliés", "session/sans-refresh",
        [$conservation, 'apercu.droits.mapNotNull(droitsParCode::get).toSet()', 'emptySet()']);
    mutant("actions oubliées", "session/sans-refresh",
        [$conservation, 'Menu(titre, chemin, actions,', 'Menu(titre, chemin, emptyList(),']);
    mutant("type de contenu imposé", "fichier/actif",
        [$contenus, 'contenus.getType(uri) ?: "application/octet-stream"',
            'contenus.getType(uri)?.takeIf { it.startsWith("image/") } ?: return@runCatching null']);
    mutant("taille maximale du contenu", "fichier/actif",
        [$contenus, 'contenus.openInputStream(uri) ?: throw IOException("Fichier inaccessible")',
            '(contenus.openInputStream(uri) ?: throw IOException("Fichier inaccessible")).let { source ->
                source.use { it.readNBytes(10 * 1024 * 1024) }.inputStream()
            }']);
    mutant("délai total", "fichier/actif",
        [$fil, 'connectTimeoutMillis = DELAI_HTTP_MILLIS', "connectTimeoutMillis = DELAI_HTTP_MILLIS\n            requestTimeoutMillis = 15_000"]);
    mutant("silence sans délai", "transport/muet",
        [$fil, 'socketTimeoutMillis = DELAI_HTTP_MILLIS', 'socketTimeoutMillis = 30_000']);
    mutant("relance OkHttp", "transport/sans-relance",
        [$transport, 'isOneShot() = true', 'isOneShot() = false'], [$transport, 'connexions.evictAll()', '']);
    mutant("écriture sur connexion inactive", "transport/ecriture-apres-pause", [$transport, 'connexions.evictAll()', '']);
    mutant("renvoi sur 503", "transport/503-sans-relance",
        [$transport, 'isOneShot() = true', 'isOneShot() = false']);
    mutant("lecture jamais rejouée", "transport/lecture-apres-pause",
        [$transport, 'followRedirects(false)', "followRedirects(false)\n        retryOnConnectionFailure(false)"]);
    mutant("chemin", "parcourir/nominal", [$serviceKt, '"/navires"', '"/navire"']);
    mutant("note nulle perdue", "modifier/null",
        [$serviceKt, 'corpsJson(Ordre.serializer(), corps)',
            'corpsJson(Ordre.serializer(), corps.copy(note = (corps.note as? Champ.Present)?.takeIf { it.valeur != null } ?: Champ.Absent))']);
    mutant("pagination", "parcourir/page2", [$serviceKt, 'parametre("curseur",', 'parametre("page",']);
    mutant("perte fichier", "deposer/nominal", [$echange, "valeur.octets,", "valeur.octets.dropLast(1).toByteArray(),"]);
    mutant("union", "simuler/deux", [$series, 'branches.singleOrNull { it.cle in objet }', 'branches.firstOrNull { it.cle in objet }'],
        [$series, 'require(!fermee || objet.size == 1)', '']);
    mutant("fichier long", "deposer/fichier-long", [$echange, "valeur.octets,", "valeur.octets.take(1024).toByteArray(),"]);
    mutant("note longue", "modifier/note-longue",
        [$serviceKt, 'corpsJson(Ordre.serializer(), corps)',
            'corpsJson(Ordre.serializer(), corps.copy(note = (corps.note as? Champ.Present)?.takeUnless { (it.valeur?.length ?: 0) > 80 } ?: Champ.Absent))']);
    mutant("casse du curseur", "parcourir/curseur-majuscule",
        [$serviceKt, 'parametre("curseur", `curseur`)', 'parametre("curseur", `curseur`?.lowercase())']);
    mutant("union ouverte", "simuler/autre-cle", [$series, 'require(!fermee || objet.size == 1)', '']);
    mutant("quai obligatoire absent", "parcourir/sans-quai", [$serviceKt, 'val `quai`: String?,', 'val `quai`: String? = null,']);
    my ($option_suivant) = $sources{$serviceKt} =~ /(\@Serializable\(with = SerieOptionnelle\d+::class\) val `suivant`)/;
    defined $option_suivant or die "Sérialiseur de suivant introuvable";
    mutant("curseur nul", "parcourir/suivant-null",
        [$serviceKt, $option_suivant, 'val `suivant`']);
    mutant("jeton dans un message", "modifier/champs-en-erreur", [$echange, 'valeur.replace(secret, "[masqué]")', 'valeur']);

} else {
    mutant("segment déjà encodé", "adresse/encodage", [$echange, 'c in "-._~"', 'c in "-._~%"']);
    mutant("segment vide ou spécial", "adresse/invalide", [$echange, 'valeur.isNotBlank() && valeur !in setOf(".", "..") && ', '']);
    mutant("liste éclatée", "adresse/encodage", [$client, 'liste("filtres",', 'liste("filtres_modifies",']);
    mutant("pièces perdues", "formulaire/octets", [$echange, 'valeur.filterNotNull().forEach', 'valeur.filterNotNull().take(1).forEach']);
    mutant("réponse limitée", "fichier/telechargement",
        [$fil, 'rep.bodyAsChannel().toByteArray()', 'rep.bodyAsChannel().toByteArray().also { require(it.size <= 16 * 1024 * 1024) }']);
    mutant("nom du téléchargement", "fichier/telechargement", [$echange, 'it.parameter("filename*")?.let(::nomEtendu) ?: ', '']);
    mutant("refus illisible", "refus/hors-declaration", [$fil, 'in 400..599 -> {', 'in 400..499 -> {']);
    mutant("message du problème", "refus/probleme", [$echange, '"detail", "message", "title"', '"title", "message", "detail"']);
    mutant("enfants oubliés", "session/menu-et-services",
        [$connexion, 'Menu(libelle, route.orEmpty(), droits, suivants)',
            'Menu(libelle, route.orEmpty(), droits)']);
    mutant("accès pendant une étape", "session/code-et-obligation",
        [$fil, 'etapeCourante != action.etape', 'false']);
    mutant("délai du renvoi", "session/expiration-et-renvoi", [$fil, 'if (action.renvoi && !attente.peutRenvoyer()) return ResultatAppel.RequeteInvalide', '']);
}
