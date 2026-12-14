#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${GRAALVM_HOME:?Defina GRAALVM_HOME (GraalVM 25)}"
command -v secret-tool >/dev/null || { echo 'Instale libsecret (secret-tool).' >&2; exit 1; }
./gradlew --max-workers=2 :desktop:packageUberJarForCurrentOS
out=$PWD/desktop/build/native-linux
mkdir -p "$out/lib"
cp desktop/build/compose/jars/Zaplaud-linux-*.jar "$out/app.jar"
# As assinaturas dos JARs de origem não cobrem o manifesto agregado.
zip -dq "$out/app.jar" 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.DSA' || test $? = 12
cp "$GRAALVM_HOME/lib/libjawt.so" "$out/lib/"
"$GRAALVM_HOME/bin/native-image" --no-fallback --parallelism=4 -J-Xmx7g -O3 -R:MaxNewSize=16m "$@" \
    '-H:IncludeResources=(composeResources/.*|.*skiko.*so.*|META-INF/services/.*)' \
    -jar "$out/app.jar" "$out/zaplaud"
