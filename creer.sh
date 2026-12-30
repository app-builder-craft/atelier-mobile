#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
    printf 'Usage : %s <nom affiché> <identifiant Android> <dossier neuf>\n' "$0" >&2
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

mkdir -- "$destination"
trap 'rm -rf -- "$destination"' EXIT
trap 'exit 1' HUP INT TERM
tar -C "$atelier/coque" --exclude=build --exclude=.gradle --exclude=.kotlin \
    --exclude=local.properties --exclude=.idea --exclude=.DS_Store -cf - . |
    tar -C "$destination" -xf -
cp "$atelier/.gitignore" "$destination/.gitignore"

NOM_COQUE=$nom perl -i -pe '
    BEGIN {
        $nom = $ENV{NOM_COQUE};
        $nom =~ s/([\\"\x27])/\\$1/g;
        $nom =~ s/&/&amp;/g;
        $nom =~ s/</&lt;/g;
        $nom =~ s/>/&gt;/g;
    }
    s{(<string name="app_name" formatted="false">).*?(</string>)}{$1"$nom"$2};
' "$destination/interface/src/main/res/values/strings.xml"
IDENTIFIANT_COQUE=$identifiant perl -i -pe 's/^identifiant=.*/identifiant=$ENV{IDENTIFIANT_COQUE}/' \
    "$destination/gradle.properties"

trap - EXIT HUP INT TERM
printf 'Coque créée dans %s\n' "$destination"
