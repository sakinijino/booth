#!/usr/bin/env bash
# Runs on Linux before allocating a Mac. No tag output means build a new DMG.
set -euo pipefail

build() {
  echo "Building for macOS: $1"
  exit 0
}

# macOS-only releases leave Latest pointing to the Android updater's version.
release=$(gh api "repos/$GITHUB_REPOSITORY/releases?per_page=30" \
  --jq '[.[] | select(.draft == false and .prerelease == false)] | max_by(.published_at)') || build "no available release"
stable='^v[1-9][0-9]{0,3}\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})$'
base=$(jq -er 'select(.draft == false and .prerelease == false) | .tag_name' <<<"$release") || build "no stable release"
[[ "$base" =~ $stable ]] || build "unrecognized previous tag"
git merge-base --is-ancestor "refs/tags/$base" HEAD || build "release is outside this history"

# New paths, shared code, replay data, build scripts or Mac metadata all trigger a build.
git diff --quiet --no-renames "refs/tags/$base" HEAD -- . \
  ':(exclude)android/' ':(exclude)ios/' ':(exclude)scripts/ios' ':(exclude)docs/android/' ':(exclude)docs/ios/' \
  ':(exclude)README.md' ':(exclude)CONTRIBUTING.md' \
  ':(exclude).github/reuse-macos.sh' ':(exclude).github/workflows/release.yml' \
  ':(exclude).github/workflows/testflight.yml' ':(exclude).github/testflight/' \
  || build "desktop inputs changed"

dmg=Booth-macOS-arm64.dmg
asset=$(jq -ec --arg name "$dmg" '[.assets[] | select(.name == $name and .state == "uploaded")]
  | select(length == 1) | .[0]' <<<"$release") || build "missing or ambiguous DMG"
digest=$(jq -r '.digest' <<<"$asset")
[[ "$digest" =~ ^sha256:[0-9a-f]{64}$ ]] || build "missing SHA-256"

# Preserve the actual Mac version even after several consecutive Android releases.
label=$(jq -r '.label // ""' <<<"$asset")
mac_tag=$base
if [[ -n "$label" ]]; then
  mac_tag=${label#"$dmg · "}
  [[ "$mac_tag" =~ $stable ]] || build "unknown DMG label"
fi

gh release download "$base" --repo "$GITHUB_REPOSITORY" --pattern "$dmg" --dir "$RUNNER_TEMP"
# A corrupt download must never be published.
(cd "$RUNNER_TEMP" && echo "${digest#sha256:}  $dmg" | sha256sum -c -)
echo "Reusing macOS $mac_tag from $base"
echo "tag=$mac_tag" >> "$GITHUB_OUTPUT"
