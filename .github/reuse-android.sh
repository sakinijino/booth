#!/usr/bin/env bash
# Reuse only on explicit request. An incorrect request must fail the release
# rather than silently signing a new version or shipping an outdated package.
set -euo pipefail
tag=$(git log -1 --format='%(trailers:key=Reuse-Android,valueonly)')
[[ -n "$tag" ]] || exit 0
[[ "$tag" =~ ^v[1-9][0-9]{0,3}\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})$ ]]
git merge-base --is-ancestor "refs/tags/$tag" HEAD

apk=Booth-Android.apk
release=$(gh api "repos/$GITHUB_REPOSITORY/releases/latest")
digest=$(jq -er --arg tag "$tag" --arg apk "$apk" '
  select(.tag_name == $tag and .draft == false and .prerelease == false)
  | [.assets[] | select(.name == $apk and .state == "uploaded")]
  | select(length == 1) | .[0].digest' <<<"$release")
[[ "$digest" =~ ^sha256:[0-9a-f]{64}$ ]]
gh release download "$tag" --repo "$GITHUB_REPOSITORY" --pattern "$apk" --dir "$RUNNER_TEMP"
(cd "$RUNNER_TEMP" && echo "${digest#sha256:}  $apk" | sha256sum -c -)
echo "Reusing Android $tag"
echo "tag=$tag" >> "$GITHUB_OUTPUT"
