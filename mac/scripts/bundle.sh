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

cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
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
codesign --force --sign - --deep "$APP"

echo "Built $APP"
echo "Run: open $APP"
