#!/usr/bin/env bash
set -euo pipefail

langues=
if [[ ${1:-} == --langues && $# == 5 ]]; then
    langues=$2
    shift 2
elif [[ ${4:-} == --langues && $# == 5 ]]; then
    langues=$5
    set -- "$1" "$2" "$3"
fi
if [[ $# != 3 ]]; then
    printf 'Usage : %s [--langues en,es] <nom affiché> <identifiant Android> <dossier neuf>\n' "$0" >&2
    exit 2
fi

nom=$1
identifiant=$2
dossier=$3
export LC_ALL=C

if [[ ! $nom =~ [^[:space:]] || $nom =~ [[:cntrl:]] ]]; then
    printf 'Le nom affiché doit contenir du texte sans caractère de contrôle.\n' >&2
    exit 2
fi
if [[ ! $identifiant =~ ^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$ ]]; then
    printf 'Identifiant Android invalide : utilisez au moins deux segments, par exemple example.mobile.\n' >&2
    exit 2
fi
if [[ -z $dossier ]]; then
    printf 'Indiquez un dossier neuf.\n' >&2
    exit 2
fi

atelier=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
parent=$(cd -- "$(dirname -- "$dossier")" && pwd -P)
destination="$parent/$(basename -- "$dossier")"
case "$destination/" in
    "$atelier/coque/"*)
        printf 'Créez la copie en dehors de la coque source.\n' >&2
        exit 2
        ;;
esac

revision=$(git -C "$atelier" rev-parse HEAD)
mkdir -- "$destination"
trap 'rm -rf -- "$destination"' EXIT
trap 'exit 1' HUP INT TERM
git -C "$atelier" archive --format=tar "$revision:coque" | tar -C "$destination" -xf -
git -C "$atelier" show "$revision:.gitignore" > "$destination/.gitignore"
printf '%s\n' "$revision" > "$destination/.atelier-revision"

python3 "$atelier/langues/creer.py" "$atelier" "$destination" "$langues"
NOM_COQUE=$nom perl -i -pe '
    BEGIN {
        $nom = $ENV{NOM_COQUE};
        $nom =~ s/([\\"\x27])/\\$1/g;
        $nom =~ s/&/&amp;/g;
        $nom =~ s/</&lt;/g;
        $nom =~ s/>/&gt;/g;
    }
    s{(<string name="app_name" formatted="false">).*?(</string>)}{$1"$nom"$2};
' "$destination/interface/src/main/res/"values*/strings.xml
python3 "$destination/gradle/traductions.py" "$destination/interface/src/main/res" --initialiser
IDENTIFIANT_COQUE=$identifiant perl -i -pe 's/^identifiant=.*/identifiant=$ENV{IDENTIFIANT_COQUE}/' \
    "$destination/gradle.properties"

cache=$(mktemp -d)
trap 'rm -rf -- "$destination" "$cache"' EXIT
if ! "$destination/actualiser-atelier" "${ATELIER_VERSION_ESSAI:-}" \
    --project-cache-dir "$cache" --max-workers=2; then
    printf 'Création impossible. Vérifiez que la version de l’atelier est disponible et que le dépôt Ivy est accessible.\n' >&2
    exit 1
fi
rm -rf -- "$cache"
rmdir "$destination/.gradle"

trap - EXIT HUP INT TERM
printf 'Coque créée dans %s\n' "$destination"
