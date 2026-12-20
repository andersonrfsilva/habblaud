#!/usr/bin/env bash
# Compila o app do iPad e o instala no Mac como "Zaplaud iPad" (Catalyst, só para uso local).
# Assina com a primeira identidade "Apple Development" do Chaveiro (ou ZAPLAUD_MAC_IDENTITY); sem ela, ad hoc.
# Com time, a sessão volta ao Chaveiro; as notificações funcionam nos dois casos.
# Uso no Mac, dentro de uma cópia do repositório: bash scripts/ipad-mac-install.sh
set -u
root=$(cd "$(dirname "$0")/.." && pwd)
export DEVELOPER_DIR=${DEVELOPER_DIR:-$HOME/Applications/Xcode-26.3.0.app/Contents/Developer}
export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home} PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH
cd "$root" && caffeinate -i nice -n 10 bash scripts/ios-build.sh device > build.log 2>&1; b=$?; echo build=$b
grep -E "^e: |: error:|BUILD (SUCCEEDED|FAILED)" build.log | sort -u | head; [ $b = 0 ] || exit 1
src=$root/ios/build/DerivedData/Build/Products/Release-iphoneos/Zaplaud.app
dst="$HOME/Applications/Zaplaud iPad.app"; tmp=$root/ios/build/mac/new.app
rm -rf "$tmp"; mkdir -p "$tmp/Contents/MacOS" "$tmp/Contents/Resources"
for f in "$src"/*; do b=$(basename "$f"); case "$b" in Zaplaud|Info.plist|_CodeSignature) ;; Frameworks) ditto "$f" "$tmp/Contents/Frameworks";; *) ditto "$f" "$tmp/Contents/Resources/$b";; esac; done
xcrun vtool -set-build-version maccatalyst 14.0 26.2 -replace -output "$tmp/Contents/MacOS/Zaplaud" "$src/Zaplaud"
# O projeto iOS não tem catálogo de ícones: o Dock e o Finder usam o .icns gerado do ícone do desktop.
set_dir=$root/ios/build/mac/Zaplaud.iconset; rm -rf "$set_dir"; mkdir -p "$set_dir"
for s in 16 32 128 256 512; do
  sips -z $s $s "$root/android/desktop/icons/zaplaud.png" --out "$set_dir/icon_${s}x${s}.png" >/dev/null
  d=$((s * 2)); [ $d -le 512 ] && sips -z $d $d "$root/android/desktop/icons/zaplaud.png" --out "$set_dir/icon_${s}x${s}@2x.png" >/dev/null
done
iconutil -c icns "$set_dir" -o "$tmp/Contents/Resources/Zaplaud.icns" || exit 1
p="$tmp/Contents/Info.plist"; cp "$src/Info.plist" "$p"
plutil -replace CFBundleSupportedPlatforms -json '["MacOSX"]' "$p"; plutil -replace LSMinimumSystemVersion -string 11.0 "$p"; plutil -remove LSRequiresIPhoneOS "$p" 2>/dev/null
plutil -replace CFBundleName -string "Zaplaud iPad" "$p"; plutil -replace CFBundleDisplayName -string "Zaplaud iPad" "$p"; plutil -replace CFBundleIdentifier -string br.com.xlinx.zaplaud.ipad "$p"
plutil -replace CFBundleIconFile -string Zaplaud "$p"
id=${ZAPLAUD_MAC_IDENTITY:-$(security find-identity -v -p codesigning | awk -F'"' '/Apple Development/ {print $2; exit}')}
codesign --force --deep --sign "${id:--}" "$tmp" || exit 1; echo "assinado: ${id:-ad hoc}"
osascript -e 'quit app id "br.com.xlinx.zaplaud.ipad"' 2>/dev/null; sleep 2; pkill -f "Zaplaud iPad.app/Contents/MacOS" 2>/dev/null; sleep 1
rm -rf "$dst"; mv "$tmp" "$dst"
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$dst"
open "$dst"; sleep 10; pgrep -fl "Zaplaud iPad.app" | cut -c1-90
