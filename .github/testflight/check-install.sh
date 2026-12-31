#!/usr/bin/env bash
# Exercise the public install command in isolation, without a phone or signing account.
set -euo pipefail
work=$(mktemp -d "${TMPDIR:-/tmp}/booth-install.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work/Booth test"/{scripts,bin,ios}
cp scripts/booth scripts/ios "$work/Booth test/scripts/"
cd "$work/Booth test"
export PATH="$PWD/bin:/usr/bin:/bin"
unset BOOTH_IOS_DEVICE

cat > bin/xcodebuild <<'STUB'
#!/bin/bash
set -eu
echo "$*" >> calls
case "$*" in
  -checkFirstLaunchStatus) ;;
  *-showBuildSettings*) printf '[{"target":"Booth","buildSettings":{"DEVELOPMENT_TEAM":"%s"}}]' "$TEAM" ;;
  *CODE_SIGNING_ALLOWED=NO*) ;;
  *-allowProvisioningUpdates*-allowProvisioningDeviceRegistration*build) exit "${BUILD_RESULT:-0}" ;;
  *) exit 86 ;;
esac
STUB
cat > bin/xcrun <<'STUB'
#!/bin/bash
set -eu
echo "$*" >> calls
case "$*" in
  "devicectl list devices "*)
    while [[ "$1" != --json-output ]]; do shift; done
    printf '{"result":{"devices":[%s]}}' "$PHONES" > "$2" ;;
  "devicectl device install app "*)
    [[ "$6" == "$EXPECTED" && "$7" == "$PWD/dist/ios/Device/Build/Products/Debug-iphoneos/Booth.app" ]]
    exit "${INSTALL_RESULT:-0}" ;;
  *) exit 87 ;;
esac
STUB
chmod +x bin/xcodebuild bin/xcrun

check() {
  local name=$1 devices=$2 status=$3 match=$4 result=0
  shift 4
  : > calls
  PHONES="$devices" ./scripts/booth ios "$@" > output 2>&1 || result=$?
  if [[ $result != "$status" ]] || ! grep -Fq -- "$match" calls output ||
     { [[ "$status" != 0 && "$status" != 41 ]] && grep -q 'device install app' calls; }; then
    echo "Failed: $name (exit $result, expected $status)" >&2
    cat calls output >&2
    exit 1
  fi
  echo "Passed: $name"
}

export TEAM=TEAM123456 EXPECTED=00001234-1111111111111111
phone='{"properties":{"hardware":{"deviceType":"iPhone","reality":"physical","udid":"00001234-1111111111111111"}}}'
other='{"hardwareProperties":{"deviceType":"iPhone","reality":"physical","udid":"00001234-2222222222222222"}}'
sim='{"properties":{"hardware":{"deviceType":"iPhone","reality":"simulated","udid":"AAAA"}}}'
ipad='{"properties":{"hardware":{"deviceType":"iPad","reality":"physical","udid":"BBBB"}}}'
check no-device '' 1 '未找到可用' install
check no-iphone "$sim,$ipad" 1 '未找到可用' install
check one-iphone "$sim,$ipad,$phone" 0 "device install app --device $EXPECTED" install
check ambiguous "$phone,$other" 1 '00001234-2222222222222222' install
BOOTH_IOS_DEVICE=00001234-2222222222222222 EXPECTED=00001234-2222222222222222 \
  check selected "$phone,$other" 0 'device install app --device 00001234-2222222222222222' install
BOOTH_IOS_DEVICE=00001234-3333333333333333 check absent "$phone" 1 BOOTH_IOS_DEVICE install
check extra-args "$phone" 2 BOOTH_IOS_DEVICE install wrong-device
TEAM='' check missing-team "$phone" 1 DEVELOPMENT_TEAM install
BUILD_RESULT=40 check failed-sign "$phone" 40 -allowProvisioningUpdates install
INSTALL_RESULT=41 check failed-install "$phone" 41 'device install app' install
touch ios/Local.xcconfig
check local-config "$phone" 0 "-xcconfig $PWD/ios/Local.xcconfig" install
check unsigned-default "$phone" 0 CODE_SIGNING_ALLOWED=NO
if grep -Eq 'xcconfig|devicectl|allowProvisioning' calls; then exit 1; fi
