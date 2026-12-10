#!/bin/bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
DIST_DIR="$SCRIPT_DIR/dist"
STAGE_MAC="/tmp/cadence-mac-stage"
STAGE_IOS="/tmp/cadence-ios-stage"
MAC_BUILD_DIR="/tmp/cadence-mac-build"
IOS_BUILD_DIR="/tmp/cadence-ios-build"

SKIP_BUILD=0
MAC_ONLY=0
for arg in "$@"; do
  case "$arg" in
    --skip-build) SKIP_BUILD=1 ;;
    --mac-only) MAC_ONLY=1 ;;
  esac
done

export DEVELOPER_DIR="/Applications/Xcode.app/Contents/Developer"

if [[ "$SKIP_BUILD" -eq 0 ]]; then
  echo "Building macOS Release (Universal arm64 + x86_64)..."
  xcodebuild -project "$SCRIPT_DIR/Cadence.xcodeproj" \
    -scheme Cadence \
    -configuration Release \
    -destination 'platform=macOS' \
    -derivedDataPath "$MAC_BUILD_DIR" \
    ARCHS="arm64 x86_64" \
    ONLY_ACTIVE_ARCH=NO \
    CODE_SIGNING_ALLOWED=NO \
    build

  if [[ "$MAC_ONLY" -eq 0 ]]; then
    echo "Building iOS Release..."
    xcodebuild -project "$SCRIPT_DIR/Cadence.xcodeproj" \
      -scheme Cadence \
      -configuration Release \
      -destination 'generic/platform=iOS' \
      -derivedDataPath "$IOS_BUILD_DIR" \
      CODE_SIGNING_ALLOWED=NO \
      build
  fi
fi

MAC_APP_SRC="$MAC_BUILD_DIR/Build/Products/Release/Cadence.app"
IOS_APP_SRC="$IOS_BUILD_DIR/Build/Products/Release-iphoneos/Cadence.app"

if [[ ! -d "$MAC_APP_SRC" ]]; then
  echo "Error: macOS app not found at $MAC_APP_SRC"
  exit 1
fi
if [[ "$MAC_ONLY" -eq 0 && ! -d "$IOS_APP_SRC" ]]; then
  echo "Error: iOS app not found at $IOS_APP_SRC"
  exit 1
fi

mkdir -p "$DIST_DIR"

# 1. Stage macOS update bundle with 1-click updater script
rm -rf "$STAGE_MAC"
mkdir -p "$STAGE_MAC/Cadence-Mac-Update"
cp -R "$MAC_APP_SRC" "$STAGE_MAC/Cadence-Mac-Update/Cadence.app"
codesign --force --deep --sign - "$STAGE_MAC/Cadence-Mac-Update/Cadence.app"

cat > "$STAGE_MAC/Cadence-Mac-Update/Install or Update Cadence.command" <<'EOF'
#!/bin/bash
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
NEW_APP="$HERE/Cadence.app"
DEST_APP="/Applications/Cadence.app"

if [[ ! -d "$NEW_APP" ]]; then
  echo "Could not find Cadence.app next to this installer."
  exit 1
fi

echo "Updating Cadence (keeping all your settings, login, and downloads)..."

if pgrep -x "Cadence" >/dev/null 2>&1; then
  osascript -e 'tell application "Cadence" to quit' >/dev/null 2>&1 || true
  for _ in {1..20}; do
    if ! pgrep -x "Cadence" >/dev/null 2>&1; then
      break
    fi
    sleep 0.25
  done
  pkill -x "Cadence" >/dev/null 2>&1 || true
fi

xattr -dr com.apple.quarantine "$NEW_APP" >/dev/null 2>&1 || true

rm -rf "$DEST_APP"
cp -R "$NEW_APP" "$DEST_APP"
xattr -dr com.apple.quarantine "$DEST_APP" >/dev/null 2>&1 || true

echo "Cadence updated in /Applications/Cadence.app! Launching..."
open "$DEST_APP"
EOF

chmod +x "$STAGE_MAC/Cadence-Mac-Update/Install or Update Cadence.command"

rm -f "$DIST_DIR/Cadence-Mac-Update.zip" "$DIST_DIR/Cadence-macOS.zip"
ditto -c -k --sequesterRsrc --keepParent "$STAGE_MAC/Cadence-Mac-Update" "$DIST_DIR/Cadence-Mac-Update.zip"
ditto -c -k --sequesterRsrc --keepParent "$STAGE_MAC/Cadence-Mac-Update/Cadence.app" "$DIST_DIR/Cadence-macOS.zip"

# 2. Stage iOS IPA (same bundle ID com.cadence.music.apple so AltStore/SideStore updates in-place keeping all data)
if [[ "$MAC_ONLY" -eq 0 ]]; then
  rm -rf "$STAGE_IOS"
  mkdir -p "$STAGE_IOS/Payload"
  cp -R "$IOS_APP_SRC" "$STAGE_IOS/Payload/Cadence.app"
  rm -f "$DIST_DIR/Cadence-iOS-Update.ipa"
  (cd "$STAGE_IOS" && zip -r -y "$DIST_DIR/Cadence-iOS-Update.ipa" Payload >/dev/null)
fi

# 3. Mirror to USB drive if mounted (remove stale unzipped folders that lose signatures on FAT32)
if [[ -d "/Volumes/ESD-USB/Cadence" ]]; then
  rm -rf /Volumes/ESD-USB/Cadence/MacBook/Cadence.app /Volumes/ESD-USB/Cadence/MacBook/Cadence-Mac-Update
  mkdir -p /Volumes/ESD-USB/Cadence/MacBook /Volumes/ESD-USB/Cadence/iPhone
  cp "$DIST_DIR/Cadence-Mac-Update.zip" /Volumes/ESD-USB/Cadence/MacBook/Cadence-Mac-Update.zip
  cp "$DIST_DIR/Cadence-macOS.zip" /Volumes/ESD-USB/Cadence/MacBook/Cadence-macOS.zip
  if [[ "$MAC_ONLY" -eq 0 ]]; then
    cp "$DIST_DIR/Cadence-iOS-Update.ipa" /Volumes/ESD-USB/Cadence/iPhone/Cadence.ipa
  fi
  cp "$SCRIPT_DIR/INSTALL.md" /Volumes/ESD-USB/Cadence/INSTALL.md
fi

echo "Done! AirDrop-ready packages:"
echo "  MacBook (with 1-click installer): $DIST_DIR/Cadence-Mac-Update.zip"
echo "  MacBook (standalone .app zip):     $DIST_DIR/Cadence-macOS.zip"
echo "  iPhone:                            $DIST_DIR/Cadence-iOS-Update.ipa"
