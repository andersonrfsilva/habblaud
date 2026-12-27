#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
GRAALVM_HOME=${GRAALVM_HOME:-$(bash desktop/graalvm.sh)}
pinned=$(awk '$1 == "linux-x64" {print $2}' desktop/graalvm.lock)
grep -qx "GRAALVM_VERSION=\"$pinned\"" "$GRAALVM_HOME/release" \
    || { echo "GRAALVM_HOME não é o GraalVM fixado ($pinned em desktop/graalvm.lock)." >&2; exit 1; }
"$GRAALVM_HOME/bin/native-image" --version
[[ -x /usr/bin/secret-tool || -x /usr/local/bin/secret-tool || -x /run/current-system/sw/bin/secret-tool ]] \
    || { echo 'Instale libsecret (secret-tool).' >&2; exit 1; }
pgo_hash=
for arg in "$@"; do
    case $arg in
        --pgo) pgo_hash=$(sha256sum default.iprof) ;;
        --pgo=*)
            IFS=, read -ra profiles <<< "${arg#--pgo=}"
            [[ ${#profiles[@]} -gt 0 ]] || { echo 'Informe o perfil PGO.' >&2; exit 1; }
            for p in "${profiles[@]}"; do
                [[ $(realpath -m -- "$p") != /tmp/* ]] || { echo 'Perfil PGO em /tmp não é reproduzível; guarde-o fora do /tmp.' >&2; exit 1; }
            done
            pgo_hash=$(sha256sum -- "${profiles[@]}")
            ;;
    esac
done
./gradlew --max-workers=2 :desktop:packageUberJarForCurrentOS
out=$PWD/desktop/build/native-linux
mkdir -p "$out/lib"
rm -f "$out"/*.so # sobras de outro build entrariam no pacote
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

sed -n 's/^ *versionName = "\(.*\)".*/\1/p' app/build.gradle.kts > "$out/VERSION"
cat > "$out/launch" <<'SH'
#!/bin/sh
set -eu
dir=$(dirname -- "$(readlink -f -- "$0")")
version=$(cat "$dir/VERSION")
root=$(dirname -- "$(dirname -- "$dir")")
# Só dentro de versions/ (install-linux.sh) o app consegue trocar a própria versão.
case $dir in "$root/versions/"*) set -- "-Dzaplaud.install=$root" "$@" ;; esac
export LD_LIBRARY_PATH="$dir"
exec "$dir/zaplaud" "-Djava.home=$dir" "-Dzaplaud.version=$version" "$@"
SH
chmod 755 "$out/launch"
(cd "$out" && tar -czf zaplaud-linux-x64.tar.gz --owner=0 --group=0 VERSION launch zaplaud ./*.so lib)
echo "$out/zaplaud-linux-x64.tar.gz"
