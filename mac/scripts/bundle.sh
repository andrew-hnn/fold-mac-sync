#!/usr/bin/env bash
# Builds FoldSync (release), assembles build/FoldSync.app and ad-hoc signs it.
# Needs only the Xcode Command Line Tools (xcode-select --install).
set -euo pipefail

cd "$(dirname "$0")/.."

VERSION="0.1.0"
BUNDLE_ID="io.github.andrewhnn.foldsync.mac"
APP="build/FoldSync.app"

swift build -c release
BIN_DIR="$(swift build -c release --show-bin-path)"

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN_DIR/FoldSync" "$APP/Contents/MacOS/FoldSync"
# App icon (Dock, Finder, and the large icon on every notification). Source: Resources/FoldSync-icon.svg.
cp Resources/FoldSync.icns "$APP/Contents/Resources/FoldSync.icns"

cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleIconFile</key>
    <string>FoldSync</string>
    <key>CFBundleExecutable</key>
    <string>FoldSync</string>
    <key>CFBundleIdentifier</key>
    <string>${BUNDLE_ID}</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>FoldSync</string>
    <key>CFBundleDisplayName</key>
    <string>FoldSync</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>${VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${VERSION}</string>
    <key>LSMinimumSystemVersion</key>
    <string>13.0</string>
    <key>LSUIElement</key>
    <true/>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSLocalNetworkUsageDescription</key>
    <string>FoldSync streams screen sharing sessions with your paired phone over the local network.</string>
    <key>NSBluetoothAlwaysUsageDescription</key>
    <string>FoldSync uses Bluetooth to sync your clipboard with your paired phone.</string>
    <key>NSMicrophoneUsageDescription</key>
    <string>FoldSync sends your voice into phone calls when you turn on Use Mac mic in calls.</string>
    <key>NSLocalNetworkUsageDescription</key>
    <string>FoldSync receives your phone's call audio over your local network when you turn on Hear calls on Mac.</string>
    <key>NSLocationUsageDescription</key>
    <string>FoldSync needs Location to see Wi-Fi network names, so it can join your phone's hotspot when you turn on Hotspot.</string>
    <key>NSLocationWhenInUseUsageDescription</key>
    <string>FoldSync needs Location to see Wi-Fi network names, so it can join your phone's hotspot when you turn on Hotspot.</string>
    <key>CFBundleURLTypes</key>
    <array>
        <dict>
            <key>CFBundleURLName</key>
            <string>${BUNDLE_ID}</string>
            <key>CFBundleURLSchemes</key>
            <array>
                <string>foldsync</string>
            </array>
        </dict>
    </array>
</dict>
</plist>
PLIST

plutil -lint "$APP/Contents/Info.plist" >/dev/null
# Screen Recording and Accessibility grants are tied to the signature. Ad-hoc signatures change on
# every build (so macOS asks again); set FOLDSYNC_SIGN_IDENTITY to a stable (e.g. self-signed)
# code-signing identity to keep the grants across rebuilds.
#
# Communication notifications (mirrored notifications show the Fold app's icon large) need the
# com.apple.developer.usernotifications.communication entitlement, which macOS only honours with a
# provisioning profile. Set FOLDSYNC_PROVISIONING_PROFILE to a macOS development profile for ${BUNDLE_ID}
# that includes it (and FOLDSYNC_SIGN_IDENTITY to a certificate in that profile). Without one the
# build is signed without entitlements and notifications show the icon as a thumbnail instead.
ENT_ARGS=()
if [ -n "${FOLDSYNC_PROVISIONING_PROFILE:-}" ]; then
    PROFILE_PLIST="$(mktemp -t foldsyncprofile).plist"
    security cms -D -i "$FOLDSYNC_PROVISIONING_PROFILE" > "$PROFILE_PLIST"
    TEAM_ID="$(plutil -extract TeamIdentifier.0 raw -o - "$PROFILE_PLIST")"
    if ! grep -q "com.apple.developer.usernotifications.communication" "$PROFILE_PLIST"; then
        echo "warning: $FOLDSYNC_PROVISIONING_PROFILE lacks the communication notifications entitlement" >&2
    fi
    cp "$FOLDSYNC_PROVISIONING_PROFILE" "$APP/Contents/embedded.provisionprofile"
    ENT_FILE="build/FoldSync.entitlements"
    cat > "$ENT_FILE" <<ENT
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>com.apple.application-identifier</key>
    <string>${TEAM_ID}.${BUNDLE_ID}</string>
    <key>com.apple.developer.team-identifier</key>
    <string>${TEAM_ID}</string>
    <key>com.apple.developer.usernotifications.communication</key>
    <true/>
</dict>
</plist>
ENT
    rm -f "$PROFILE_PLIST"
    ENT_ARGS=(--entitlements "$ENT_FILE")
fi
codesign --force --sign "${FOLDSYNC_SIGN_IDENTITY:--}" ${ENT_ARGS[@]+"${ENT_ARGS[@]}"} --deep "$APP"

echo "Built $APP"
echo "Run: open $APP"
