#!/usr/bin/env bash
# Gera desktop/build/native-macos/Zaplaud Nativo.app (arm64) e o zaplaud-macos-arm64.zip dele. Argumentos extras vão para o native-image (ex.: -O2).
set -euo pipefail
cd "$(dirname "$0")/.."
: "${GRAALVM_HOME:?Defina GRAALVM_HOME (GraalVM 25 com suporte a AWT no Darwin)}"
: "${JAVA_HOME:?Defina JAVA_HOME (JDK 17 ou 21 para o Gradle)}"
: "${ZAPLAUD_VERSION:?Defina ZAPLAUD_VERSION (ex.: 2026.12.16.1)}"
version=$(sed -n 's/^ *versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
./gradlew --max-workers=2 :desktop:packageUberJarForCurrentOS
out=$PWD/desktop/build/native-macos
work=$out/work
rm -rf "$out"
mkdir -p "$work/image"
cp desktop/build/compose/jars/Zaplaud-macos-*.jar "$work/app.jar"
# As assinaturas dos JARs de origem não cobrem o manifesto agregado.
zip -dq "$work/app.jar" 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.DSA' || test $? = 12
# -J-Xmx: o Mac de build tem 8 GiB.
"$GRAALVM_HOME/bin/native-image" --no-fallback --parallelism=3 -J-Xmx3800m -O3 -R:MaxNewSize=16m \
    -H:+UnlockExperimentalVMOptions --add-opens=java.desktop/sun.lwawt.macosx=ALL-UNNAMED \
    -H:ConfigurationFileDirectories="$PWD/desktop/native-macos" -Djava.awt.headless=false \
    '-H:IncludeResources=(composeResources/.*|.*skiko.*dylib.*|META-INF/services/.*|.*/native/darwin-aarch64/.*)' \
    "$@" -cp "$work/app.jar" br.com.xlinx.habblaud.desktop.MacMain "$work/image/zaplaud"

app="$out/Zaplaud Nativo.app"
runtime="$app/Contents/Resources/runtime"
mkdir -p "$app/Contents/MacOS" "$runtime/lib"
cp "$work/image/zaplaud" "$work/image/"*.dylib "$runtime/"
# java.home do AWT: fontes e libjawt.
cp "$GRAALVM_HOME/lib/"{libjawt.dylib,fontconfig.bfc,fontconfig.properties.src,psfontj2d.properties} "$runtime/lib/"

iconset=$work/Zaplaud.iconset
mkdir -p "$iconset"
for size in 16 32 128 256 512; do
    sips -z $size $size desktop/icons/zaplaud.png --out "$iconset/icon_${size}x${size}.png" >/dev/null
    sips -z $((size * 2)) $((size * 2)) desktop/icons/zaplaud.png --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$iconset" -o "$app/Contents/Resources/Zaplaud.icns"

printf '%s\n' "$version" > "$app/Contents/Resources/VERSION"
cat > "$app/Contents/MacOS/Zaplaud Nativo" <<'SH'
#!/bin/sh
set -eu
umask 077
cd "$(dirname "$0")/../Resources/runtime"
app=$(cd ../../.. && pwd)
version=$(cat ../VERSION)
profile="$HOME/Library/Application Support/Zaplaud Nativo"
mkdir -p "$profile"
# Dados e preferências separados do Zaplaud.app (JVM); a sessão fica no Chaveiro.
# Skiko: sem vsync o CVDisplayLink não fica acordando a 60 Hz com a janela parada; 2 drawables e cache de GPU limitado.
exec "$PWD/zaplaud" -Dzaplaud.version="$version" -Dzaplaud.install="$app" -Djava.home="$PWD" -Djava.awt.headless=false -Dzaplaud.dataDir="$profile/data" \
    -Dzaplaud.prefsNode=br/com/xlinx/zaplaud-nativo -Xmx256m \
    -Dskiko.vsync.enabled=false -Dskiko.buffering=DOUBLE -Dskiko.gpu.resourceCacheLimit=48M \
    2>"$profile/ultima-execucao.log"
SH
chmod 755 "$app/Contents/MacOS/Zaplaud Nativo"

cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleDisplayName</key><string>Zaplaud Nativo</string>
<key>CFBundleName</key><string>Zaplaud Nativo</string>
<key>CFBundleExecutable</key><string>Zaplaud Nativo</string>
<key>CFBundleIconFile</key><string>Zaplaud.icns</string>
<key>CFBundleIdentifier</key><string>br.com.xlinx.zaplaud.nativo</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>$version</string>
<key>CFBundleVersion</key><string>$ZAPLAUD_VERSION</string>
<key>LSMinimumSystemVersion</key><string>12.0</string>
<key>NSHighResolutionCapable</key><true/>
<key>NSMicrophoneUsageDescription</key><string>O Zaplaud Live usa o microfone para transcrever sua fala durante a ligação.</string>
</dict></plist>
PLIST
plutil -lint "$app/Contents/Info.plist" >/dev/null
codesign --force --deep --sign - "$app"
codesign --verify --deep "$app"
ditto -c -k --keepParent "$app" "$out/zaplaud-macos-arm64.zip" # depois da assinatura
echo "$app"
