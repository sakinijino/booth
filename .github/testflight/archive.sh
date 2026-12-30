#!/usr/bin/env bash
# Run from the repository root. The archive job never has Apple credentials.
set -euo pipefail
out="$1"
version="$2"
build="$3"
[[ "$version" =~ ^[1-9][0-9]{0,3}\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})$ ]] || {
  echo "Expected an iOS version like 2.3.0" >&2
  exit 1
}
[[ "$build" =~ ^[1-9][0-9]{0,3}\.[1-9][0-9]?$ ]] || {
  echo "Expected a numeric build number like 1.1" >&2
  exit 1
}

mkdir -p "$out"
archive="$out/Booth.xcarchive"
xcodebuild -version
xcrun --sdk iphoneos --show-sdk-version
./scripts/booth ios test
xcodebuild -quiet -project ios/Booth.xcodeproj -scheme Booth -configuration Release \
  -destination 'generic/platform=iOS' -jobs 2 -derivedDataPath "$out/DerivedData" \
  -archivePath "$archive" CODE_SIGNING_ALLOWED=NO CODE_SIGN_STYLE=Automatic \
  MARKETING_VERSION="$version" CURRENT_PROJECT_VERSION="$build" archive

app="$archive/Products/Applications/Booth.app"
value() { plutil -extract "$1" raw -o - "$app/Info.plist"; }
test "$(value CFBundleIdentifier)" = com.sakinijino.booth.ios
test "$(value CFBundleShortVersionString)" = "$version"
test "$(value CFBundleVersion)" = "$build"
test "$(value ITSAppUsesNonExemptEncryption)" = false
test -s "$app/Assets.car"
cmp testdata/replay/harvard_en_zh_s2s.jsonl "$app/harvard_en_zh_s2s.jsonl"
lipo "$app/Booth" -verify_arch arm64
ditto -c -k --keepParent "$archive" "$out/Booth.zip"
echo "Verified Booth $version ($build), iPhone arm64."
