#!/usr/bin/env bash
# Extracts a portable sqlapp Desktop package to a new folder, starts it and checks that
# it keeps running. Needs a graphical display. Usage: check_desktop_package.sh <archive>
set -euo pipefail
[ $# -eq 1 ] && [ -f "$1" ] || { echo "Expected exactly one package file: $*" >&2; exit 2; }
folder=$(mktemp -d)
pid=
cleanup() {
  if [ -n "$pid" ]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  rm -rf "$folder" || true
}
trap cleanup EXIT

case "$1" in
  *-macos-*.zip)
    ditto -x -k "$1" "$folder"
    codesign --verify --deep "$folder/sqlapp-desktop.app"
    launcher="$folder/sqlapp-desktop.app/Contents/MacOS/sqlapp-desktop" ;;
  *-linux-*.tar.gz)
    tar -xzf "$1" -C "$folder"
    launcher="$folder/sqlapp-desktop/bin/sqlapp-desktop" ;;
  *-windows-*.zip)
    "$(cygpath "$SYSTEMROOT")/System32/tar.exe" -xf "$(cygpath -w "$1")" -C "$(cygpath -w "$folder")"
    launcher="$folder/sqlapp-desktop/sqlapp-desktop.exe" ;;
  *) echo "Unknown package: $1" >&2; exit 2 ;;
esac

"$launcher" > "$folder/output.txt" 2>&1 &
pid=$!
for _ in $(seq 15); do
  sleep 1
  if ! kill -0 "$pid" 2>/dev/null; then
    status=0; wait "$pid" || status=$?
    pid=
    echo "The application ended with exit code $status:" >&2
    cat "$folder/output.txt" >&2
    exit 1
  fi
done
cat "$folder/output.txt"
if grep -q "Exception" "$folder/output.txt"; then
  echo "The application reported an exception." >&2
  exit 1
fi
echo "Started and still running after 15 seconds: $(basename "$1")"
