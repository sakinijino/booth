#!/usr/bin/env bash
# Compatibility entry point for the original build command.
set -euo pipefail
cd "$(dirname "$0")/.."
scripts/booth build
if [[ -n "${1:-}" ]]; then
  mkdir -p "$1"
  [[ ! -e "$1/Booth.app" ]] || { echo "目标已存在：$1/Booth.app" >&2; exit 1; }
  ditto target/release/bundle/macos/Booth.app "$1/Booth.app"
fi
