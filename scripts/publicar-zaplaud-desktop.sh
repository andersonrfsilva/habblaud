#!/usr/bin/env bash
# Assina (Ed25519) e publica no Updater o Zaplaud desktop de uma TAG ANOTADA, de onde o próprio app baixa a atualização.
#
# Uso: PUBLISH_TOKEN=... scripts/publicar-zaplaud-desktop.sh <tag anotada> linux|macos [--build-only] [--arquivo <pacote>] [notas]
#   linux         compila o pacote do export da tag (-O3, ~7 min)
#   macos         exige --arquivo com o .zip que native-macos.sh gerou no Mac pela mesma tag (docs/zaplaud-paridade.md)
#   --build-only  só gera, assina e confere em dados/entregas/; não pede token
# O arquivo publicado é o pacote seguido de 64 bytes: a assinatura de "<app_id>\n<versão>\n<sha256 do pacote>\n".
#
#   PUBLISH_TOKEN   token de publish do Updater (nunca commitar)
#   UPDATER_BASE    padrão https://updater.xlinx.com.br
set -euo pipefail

die() { echo "ERRO: $*" >&2; exit 1; }

USAGE='uso: scripts/publicar-zaplaud-desktop.sh <tag anotada> linux|macos [--build-only] [--arquivo <pacote>] [notas]'
BASE=${UPDATER_BASE:-https://updater.xlinx.com.br}
KEY=$HOME/.config/habblaud/zaplaud-desktop.pem
MAX_BYTES=$((200 * 1024 * 1024)) # limite do app (RELEASE_MAX_BYTES)

[ $# -ge 2 ] || die "$USAGE"
TAG=$1 PLATFORM=$2
shift 2
case $PLATFORM in
  linux) APP=zaplaud-linux-x64 EXT=tar.gz ;;
  macos) APP=zaplaud-macos-arm64 EXT=zip ;;
  *) die "$USAGE" ;;
esac
BUILD_ONLY='' FILE=''
while [[ ${1:-} == --* ]]; do
  case $1 in
    --build-only) BUILD_ONLY=1; shift ;;
    --arquivo) FILE=$(realpath -e -- "${2:?--arquivo pede o pacote}"); shift 2 ;;
    *) die "$USAGE" ;;
  esac
done
[ $# -le 1 ] || die "argumentos demais; ponha as notas entre aspas."
NOTES=${1:-}
[ "$PLATFORM" = macos ] || [ -z "$FILE" ] || die "--arquivo é só do macos; o linux sai do export da tag."
TOKEN=${PUBLISH_TOKEN:-}
unset PUBLISH_TOKEN # o Gradle não precisa herdar o token
[ -n "$BUILD_ONLY" ] || [ -n "$TOKEN" ] || die "defina PUBLISH_TOKEN (token de publish do Updater)."

REPO=$(cd "$(dirname "$0")/.." && pwd)
SRC=$("$REPO/../../_geral/release.sh" export "$REPO" "$TAG")
WORK=$(mktemp -d)
PART=
trap 'rm -rf "$SRC" "$WORK" ${PART:+"$PART"}' EXIT

VERSION=$(sed -n 's/^ *versionName = "\([^"]*\)".*/\1/p' "$SRC/android/app/build.gradle.kts")
[[ $VERSION =~ ^[0-9]{1,9}(\.[0-9]{1,9}){1,3}$ ]] || die "versão inválida no build.gradle.kts de $TAG."
PUBLIC=$(sed -n 's/^private const val UPDATE_KEY = "\([^"]*\)"$/\1/p' \
  "$SRC/android/shared/src/jvmMain/kotlin/br/com/xlinx/habblaud/AppUpdate.jvm.kt")
[ -n "$PUBLIC" ] || die "$TAG não traz a chave pública do desktop."
base64 -d <<<"$PUBLIC" > "$WORK/publica.der"

message() { printf '%s\n%s\n%s\n' "$APP" "$VERSION" "$(sha256sum < "$1" | cut -d' ' -f1)"; }

# Confere o arquivo final como o app confere: assinatura com a chave pública da tag e VERSION de dentro do pacote.
check_signed() {
  local pack=$WORK/conferir inner
  [ "$(stat -c %s "$1")" -le "$MAX_BYTES" ] || die "o arquivo passa de 200 MiB; o app o recusaria."
  head -c -64 "$1" > "$pack"
  tail -c 64 "$1" > "$pack.sig"
  message "$pack" > "$pack.msg"
  openssl pkeyutl -verify -pubin -keyform DER -inkey "$WORK/publica.der" -rawin -in "$pack.msg" -sigfile "$pack.sig" >/dev/null 2>&1 \
    || die "a assinatura não confere com a chave pública de $TAG."
  if [ "$PLATFORM" = linux ]; then inner=$(tar -xzOf "$pack" VERSION)
  else inner=$(unzip -p "$pack" 'Zaplaud Nativo.app/Contents/Resources/VERSION'); fi
  [ "$inner" = "$VERSION" ] || die "o pacote é da versão ${inner:-desconhecida}; a tag é $VERSION."
  rm -f "$pack"
}

DEST="$REPO/dados/entregas/zaplaud-$VERSION-$TAG-$PLATFORM.$EXT"
if [ -f "$DEST" ]; then
  [ -z "$FILE" ] || die "$DEST já existe; publique-o sem --arquivo ou apague-o antes."
  echo "==> Reaproveitando $DEST"
  check_signed "$DEST"
else
  [ -f "$KEY" ] || die "chave privada ausente: $KEY"
  if [ "$PLATFORM" = linux ]; then
    echo "==> Compilando $TAG ($VERSION)..."
    cp "$REPO/android/local.properties" "$SRC/android/"
    (cd "$SRC/android" && env -u ZAPLAUD_RAPIDO JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk}" bash desktop/native-linux.sh)
    FILE=$SRC/android/desktop/build/native-linux/$APP.$EXT
  fi
  [ -n "$FILE" ] || die "o macos exige --arquivo com o .zip gerado no Mac por esta tag."
  mkdir -p "${DEST%/*}"
  message "$FILE" > "$WORK/msg"
  openssl pkeyutl -sign -inkey "$KEY" -rawin -in "$WORK/msg" -out "$WORK/sig"
  PART="$DEST.part"
  cat "$FILE" "$WORK/sig" > "$PART"
  # Só um arquivo conferido ganha o nome final, que as próximas execuções reaproveitam.
  check_signed "$PART"
  mv "$PART" "$DEST"
fi
SHA=$(sha256sum "$DEST" | cut -d' ' -f1)
echo "==> Pacote conferido: $DEST"
echo "    SHA-256: $SHA"
[ -z "$BUILD_ONLY" ] || exit 0

echo "==> Publicando $APP $VERSION em $BASE..."
RESPONSE=$(printf 'X-Publish-Token: %s\n' "$TOKEN" | curl -fsS -H @- \
  --form-string "version=$VERSION" \
  --form-string "notes=${NOTES:+$NOTES }[tag $TAG]" \
  -F "file=@$DEST" \
  "$BASE/api/apps/$APP/versions")
REMOTE=$(jq -r .sha256 <<<"$RESPONSE")
[ "$REMOTE" = "$SHA" ] || die "o Updater gravou outro SHA-256: $REMOTE."

STATUS=$(curl -sS -o "$WORK/check.json" -w '%{http_code}' "$BASE/api/check?app=$APP&versao=0")
case $STATUS in
  200)
    LATEST=$(jq -r .latest "$WORK/check.json")
    [ "$LATEST" = "$VERSION" ] || die "publicado, mas o Updater anuncia $LATEST."
    echo "==> Publicado: os computadores já encontram a $VERSION."
    ;;
  403)
    echo "==> Publicado, mas o app $APP nasceu PRIVADO no Updater: os computadores ainda não o enxergam."
    echo "    Um administrador precisa marcá-lo como público no painel ($BASE)."
    ;;
  *) die "publicado, mas a consulta anônima respondeu HTTP $STATUS." ;;
esac
