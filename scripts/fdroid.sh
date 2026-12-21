#!/usr/bin/env bash
# Publie Flashboard par F-Droid. Tout passe par Docker : rien à installer sur l'hôte.
#
#   scripts/fdroid.sh depot             construit l'APK release et (re)génère le dépôt F-Droid personnel
#   scripts/fdroid.sh publier           envoie ce dépôt sur un serveur web (FDROID_CIBLE, destination rsync)
#   scripts/fdroid.sh recette <url>     écrit la recette à proposer au dépôt officiel (fdroiddata)
#
# Deux voies, deux signatures :
# - le dépôt personnel sert NOTRE APK, signé par notre clé release ; les testeurs ajoutent son adresse dans F-Droid ;
# - le dépôt officiel recompile l'application depuis le dépôt git public et la signe avec SA clé : on ne lui
#   envoie qu'une recette, par une demande de fusion sur https://gitlab.com/fdroid/fdroiddata.
#
# Variables :
#   FDROID_DIR     dossier du dépôt personnel (défaut : fdroid-depot/ à la racine, hors git). Il contient la clé
#                  qui signe l'index : la perdre oblige les testeurs à rajouter le dépôt. À sauvegarder.
#   FDROID_URL     adresse publique du dépôt, par exemple https://exemple.org/fdroid/repo (demandée à la création)
#   GRADLE_CACHE   cache de Gradle à réutiliser (défaut : android/.gradle-home)
#   FDROID_CIBLE   destination rsync de « publier », par exemple moi@serveur:/var/www/fdroid/repo/
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
DEPOT=${FDROID_DIR:-$ROOT/fdroid-depot}
ID=fr.syziel.flashboard
GRADLE=$ROOT/android/app/build.gradle.kts
SDK=ghcr.io/cirruslabs/android-sdk:35
FDROID=registry.gitlab.com/fdroid/docker-executable-fdroidserver:master

version_name() { sed -n 's/.*versionName = "\(.*\)".*/\1/p' "$GRADLE"; }
version_code() { sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' "$GRADLE"; }
fdroid() { docker run --rm -v "$DEPOT":/repo "$FDROID" "$@"; }
erreur() { echo "Erreur : $*" >&2; exit 1; }

depot() {
    [ -f "$ROOT/android/keystore/flashboard-release.jks" ] && [ -f "$ROOT/android/keystore/keystore.properties" ] || erreur "clé release ou keystore.properties absents de android/keystore/ : l'APK ne serait pas signé."
    mkdir -p "$DEPOT"
    if [ ! -f "$DEPOT/config.yml" ]; then
        [ -n "${FDROID_URL:-}" ] || erreur "premier lancement : donnez l'adresse publique du dépôt, FDROID_URL=https://…/fdroid/repo"
        echo "Création du dépôt dans $DEPOT (clé de signature de l'index comprise)…"
        fdroid init
        cat >> "$DEPOT/config.yml" <<YML
repo_url: $FDROID_URL
repo_name: Flashboard (bêta)
repo_description: Versions bêta de Flashboard, signées par leur auteur.
YML
    fi

    echo "Compilation de la version $(version_name) ($(version_code))…"
    docker run --rm -v "$ROOT/android":/w -v "${GRADLE_CACHE:-$ROOT/android/.gradle-home}":/g -w /w -e GRADLE_USER_HOME=/g "$SDK" \
        ./gradlew assembleRelease testDebugUnitTest -q --no-daemon
    mkdir -p "$DEPOT/repo"
    cp "$ROOT/android/app/build/outputs/apk/release/app-release.apk" "$DEPOT/repo/${ID}_$(version_code).apk"

    # Fiche de l'application : la licence ici, les textes et l'icône repris de fastlane/, par langue.
    mkdir -p "$DEPOT/metadata/$ID"
    cat > "$DEPOT/metadata/$ID.yml" <<YML
Categories:
  - Sports & Health
License: Apache-2.0
AuthorName: $(git -C "$ROOT" config user.name || echo Flashboard)
YML
    cp -r "$ROOT/fastlane/metadata/android/." "$DEPOT/metadata/$ID/"
    mkdir -p "$DEPOT/repo/icons" && cp "$ROOT/fastlane/metadata/android/en-US/images/icon.png" "$DEPOT/repo/icons/icon.png"   # icône du dépôt lui-même

    fdroid update
    echo
    echo "Dépôt prêt : $DEPOT/repo"
    echo "À servir tel quel en HTTPS à l'adresse indiquée dans $DEPOT/config.yml (repo_url)."
}

publier() {
    [ -d "$DEPOT/repo" ] || erreur "pas de dépôt : lancez d'abord « $0 depot »."
    [ -n "${FDROID_CIBLE:-}" ] || erreur "donnez la destination rsync, FDROID_CIBLE=moi@serveur:/chemin/fdroid/repo/"
    rsync -av --delete "$DEPOT/repo/" "$FDROID_CIBLE"
}

recette() {
    local url=${1:-}
    [ -n "$url" ] || erreur "donnez l'adresse du dépôt git public : $0 recette https://…/flashboard"
    url=${url%.git}
    local tag="v$(version_name)"
    local commit
    commit=$(git -C "$ROOT" rev-parse -q --verify "$tag^{commit}") || erreur "le tag $tag n'existe pas : posez-le sur la version à publier, puis poussez-le sur le dépôt public."
    mkdir -p "$ROOT/dist"
    cat > "$ROOT/dist/$ID.yml" <<YML
Categories:
  - Sports & Health
License: Apache-2.0
AuthorName: $(git -C "$ROOT" config user.name || echo Flashboard)
SourceCode: $url
IssueTracker: $url/issues

AutoName: Flashboard

RepoType: git
Repo: $url.git

Builds:
  - versionName: $(version_name)
    versionCode: $(version_code)
    commit: $commit
    subdir: android/app
    gradle:
      - yes

AutoUpdateMode: Version
UpdateCheckMode: Tags
CurrentVersion: $(version_name)
CurrentVersionCode: $(version_code)
YML
    echo "Recette écrite : $ROOT/dist/$ID.yml"
    echo "À déposer dans metadata/$ID.yml d'un fork de https://gitlab.com/fdroid/fdroiddata, par une demande de fusion."
}

case ${1:-} in
    depot) depot ;;
    publier) publier ;;
    recette) shift; recette "$@" ;;
    *) sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac
