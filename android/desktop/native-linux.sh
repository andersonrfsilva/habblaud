#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${GRAALVM_HOME:?Defina GRAALVM_HOME (GraalVM 25)}"
version=$("$GRAALVM_HOME/bin/native-image" --version)
printf '%s\n' "$version"
[[ $version =~ ^native-image[[:blank:]]+25\. ]] || { echo 'Use GraalVM Native Image 25.x.' >&2; exit 1; }
[[ -x /usr/bin/secret-tool || -x /usr/local/bin/secret-tool || -x /run/current-system/sw/bin/secret-tool ]] \
    || { echo 'Instale libsecret (secret-tool).' >&2; exit 1; }
pgo_hash=
for arg in "$@"; do
    case $arg in
        --pgo) pgo_hash=$(sha256sum default.iprof) ;;
        --pgo=*)
            IFS=, read -ra profiles <<< "${arg#--pgo=}"
            [[ ${#profiles[@]} -gt 0 ]] || { echo 'Informe o perfil PGO.' >&2; exit 1; }
            pgo_hash=$(sha256sum -- "${profiles[@]}")
            ;;
    esac
done
./gradlew --max-workers=2 :desktop:packageUberJarForCurrentOS
out=$PWD/desktop/build/native-linux
mkdir -p "$out/lib"
cp desktop/build/compose/jars/Zaplaud-linux-*.jar "$out/app.jar"
# As assinaturas dos JARs de origem não cobrem o manifesto agregado.
zip -dq "$out/app.jar" 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.DSA' || test $? = 12
cp "$GRAALVM_HOME/lib/libjawt.so" "$out/lib/"
# ZAPLAUD_RAPIDO=1: -Ob (~1,7 min contra ~6 do -O3, binário mais lento) para testar no aparelho; release continua -O3.
opt=-O3; [[ ${ZAPLAUD_RAPIDO:-} == 1 ]] && opt=-Ob
"$GRAALVM_HOME/bin/native-image" --no-fallback --parallelism="${ZAPLAUD_NATIVE_JOBS:-$(nproc)}" -J-Xmx7g "$opt" -R:MaxNewSize=16m "$@" \
    '-H:IncludeResources=(composeResources/.*|.*skiko.*so.*|META-INF/services/.*)' \
    -jar "$out/app.jar" "$out/zaplaud"
if [[ -n $pgo_hash ]]; then
    printf '%s\n' "$pgo_hash" > "$out/pgo.sha256"
else
    rm -f "$out/pgo.sha256"
fi
