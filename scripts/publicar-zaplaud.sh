#!/usr/bin/env bash
# Compila o APK release do Zaplaud a partir de uma TAG ANOTADA (nunca da árvore de trabalho), confere e publica
# no Updater, de onde o próprio app Android baixa a atualização.
#
# Uso: PUBLISH_TOKEN=... scripts/publicar-zaplaud.sh <tag anotada> [--build-only] [notas]
#   --build-only   só gera e confere o APK em dados/entregas/, para testar no aparelho; não pede token
#   PUBLISH_TOKEN  token de publish do Updater (nunca commitar)
#   UPDATER_BASE   padrão https://updater.xlinx.com.br
set -euo pipefail

die() { echo "ERRO: $*" >&2; exit 1; }

BASE=${UPDATER_BASE:-https://updater.xlinx.com.br}
PACKAGE=br.com.xlinx.habblaud
# Impressão pública da chave dos APKs já distribuídos: com outra, o Android recusa a atualização.
CERT=82de0034cceeab999e300600bf4841fdb69e67d8cb4f8aa1f912f375e0e3a7eb

TAG=${1:?uso: scripts/publicar-zaplaud.sh <tag anotada> [--build-only] [notas]}
shift
BUILD_ONLY=
if [ "${1:-}" = --build-only ]; then BUILD_ONLY=1; shift; fi
[ $# -le 1 ] || die "argumentos demais; ponha as notas entre aspas."
NOTES=${1:-}
TOKEN=${PUBLISH_TOKEN:-}
unset PUBLISH_TOKEN # o Gradle não precisa herdar o token
[ -n "$BUILD_ONLY" ] || [ -n "$TOKEN" ] || die "defina PUBLISH_TOKEN (token de publish do Updater)."

REPO=$(cd "$(dirname "$0")/.." && pwd)
SDK=$(sed -n 's/^sdk\.dir=//p' "$REPO/android/local.properties")
TOOLS=$(printf '%s\n' "$SDK"/build-tools/* | sort -V | tail -n 1)
[ -x "$TOOLS/aapt2" ] && [ -x "$TOOLS/apksigner" ] || die "build-tools não encontrado em $SDK."

SRC=$("$REPO/../../_geral/release.sh" export "$REPO" "$TAG")
PART=
trap 'rm -rf "$SRC" ${PART:+"$PART"}' EXIT
cp "$REPO/android/local.properties" "$SRC/android/"

VERSION=$(sed -n 's/^ *versionName = "\([^"]*\)".*/\1/p' "$SRC/android/app/build.gradle.kts")
CODE=$(sed -n 's/^ *versionCode = \([0-9]*\).*/\1/p' "$SRC/android/app/build.gradle.kts")
[[ $VERSION =~ ^[0-9]{1,9}(\.[0-9]{1,9}){1,3}$ && $CODE =~ ^[0-9]+$ ]] || die "versão inválida no build.gradle.kts de $TAG."

DEST="$REPO/dados/entregas/zaplaud-$VERSION-$TAG.apk"
if [ -f "$DEST" ]; then
  echo "==> Reaproveitando $DEST"
  APK=$DEST
else
  echo "==> Compilando $TAG ($VERSION, $CODE)..."
  (cd "$SRC/android" && ./gradlew :app:assembleRelease)
  mkdir -p "${DEST%/*}"
  PART="$DEST.part"
  cp "$SRC/android/app/build/outputs/apk/release/app-release.apk" "$PART"
  APK=$PART
fi

CERTS=$("$TOOLS/apksigner" verify --print-certs "$APK" | sed -n 's/.*certificate SHA-256 digest: //p' | sort -u)
[ "$CERTS" = "$CERT" ] || die "certificado diferente do APK já distribuído: ${CERTS:-nenhum}."
BADGING=$("$TOOLS/aapt2" dump badging "$APK")
[[ $BADGING == "package: name='$PACKAGE' versionCode='$CODE' versionName='$VERSION' "* ]] ||
  die "pacote ou versão inesperados: ${BADGING%%$'\n'*}"
[[ $BADGING != *application-debuggable* ]] || die "o APK é debuggable."

# Só um APK conferido ganha o nome final, que as próximas execuções reaproveitam.
if [ -n "$PART" ]; then mv "$PART" "$DEST"; fi
SHA=$(sha256sum "$DEST" | cut -d' ' -f1)
echo "==> APK conferido: $DEST"
echo "    SHA-256: $SHA"
[ -z "$BUILD_ONLY" ] || exit 0

echo "==> Publicando zaplaud $VERSION em $BASE..."
RESPONSE=$(printf 'X-Publish-Token: %s\n' "$TOKEN" | curl -fsS -H @- \
  --form-string "version=$VERSION" \
  --form-string "notes=${NOTES:+$NOTES }[tag $TAG]" \
  -F "file=@$DEST" \
  "$BASE/api/apps/zaplaud/versions")
REMOTE=$(jq -r .sha256 <<<"$RESPONSE")
[ "$REMOTE" = "$SHA" ] || die "o Updater gravou outro SHA-256: $REMOTE."

STATUS=$(curl -sS -o "$SRC/check.json" -w '%{http_code}' "$BASE/api/check?app=zaplaud&versao=0")
case $STATUS in
  200)
    LATEST=$(jq -r .latest "$SRC/check.json")
    [ "$LATEST" = "$VERSION" ] || die "publicado, mas o Updater anuncia $LATEST."
    echo "==> Publicado: os aparelhos já encontram a $VERSION."
    ;;
  403)
    echo "==> Publicado, mas o app zaplaud nasceu PRIVADO no Updater: os aparelhos ainda não o enxergam."
    echo "    Um administrador precisa marcá-lo como público no painel ($BASE)."
    ;;
  *) die "publicado, mas a consulta anônima respondeu HTTP $STATUS." ;;
esac
