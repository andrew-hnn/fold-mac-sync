#!/usr/bin/env bash
# Builds FoldSync (release), assembles build/Bridge.app and ad-hoc signs it.
# Needs only the Xcode Command Line Tools (xcode-select --install).
set -euo pipefail

cd "$(dirname "$0")/.."

VERSION="0.1.0"
# A new build number every build: macOS keeps rendering Live Activities with a cached copy of the widget
# extension until its bundle version changes.
BUILD="${FOLDSYNC_BUILD:-$(date +%Y%m%d%H%M%S)}"
# The app is called Bridge; its ids, executable and Keychain items keep the old FoldSync name so pairing and
# macOS permissions carry over.
BUNDLE_ID="io.github.andrewhnn.foldsync.mac"
APP="build/Bridge.app"

# Keychain, Screen Recording and Accessibility grants are tied to the signature, and ad-hoc signatures
# change on every build. Set FOLDSYNC_SIGN_IDENTITY to a stable identity (e.g. "Apple Development: ...").
SIGN_ID="${FOLDSYNC_SIGN_IDENTITY:--}"
SDK="$(xcrun --sdk macosx --show-sdk-path)"
SDK_VERSION="$(xcrun --sdk macosx --show-sdk-version)"
MIN_MACOS="13.0"
# ActivityKit.framework is in the macOS SDK (for Catalyst) even where every API is macOS-unavailable
# (true through the macOS 27.2 SDK), so probe whether a macOS target can actually use it.
LIVE_PROBE="$(mktemp -t foldsynclive).swift"
printf 'import ActivityKit\nstruct P: ActivityAttributes { struct ContentState: Codable, Hashable {} }\n' > "$LIVE_PROBE"
LIVE=0
LIVE_FLAG=""
if xcrun swiftc -typecheck -sdk "$SDK" "$LIVE_PROBE" >/dev/null 2>&1; then
    # A future SDK where Mac apps may start Live Activities: compile them in (FOLDSYNC_LIVE_ACTIVITIES).
    LIVE=1
    LIVE_FLAG="-DFOLDSYNC_LIVE_ACTIVITIES"
fi
rm -f "$LIVE_PROBE"

# Swift package executables can be linked with the deployment target recorded as their SDK.
# Set the actual SDK version so macOS enables the matching system appearance.
if [ "${1:-}" = "--xcode" ]; then
    DERIVED_DATA="$(pwd)/build/xcode"
    xcodebuild -scheme FoldSync-Package -configuration Release -destination 'platform=macOS' \
        -derivedDataPath "$DERIVED_DATA" CODE_SIGNING_ALLOWED=NO CLANG_COVERAGE_MAPPING=NO \
        OTHER_SWIFT_FLAGS="$LIVE_FLAG" \
        'OTHER_LDFLAGS=-Xlinker -platform_version -Xlinker macos -Xlinker $(MACOSX_DEPLOYMENT_TARGET) -Xlinker $(SDK_VERSION)' \
        build
    BIN_DIR="$DERIVED_DATA/Build/Products/Release"
else
    # App Intents: FoldSync's constant values for appintentsmetadataprocessor (see Package.swift).
    INTENTS_DIR="$(pwd)/build/intents"
    rm -rf "$INTENTS_DIR"
    mkdir -p "$INTENTS_DIR"
    echo '["AppIntent","AppEntity","AppEnum","AppShortcutsProvider","AppIntentsPackage","EntityQuery","DynamicOptionsProvider","SetValueIntent","TransientAppEntity"]' > "$INTENTS_DIR/protocols.json"
    export FOLDSYNC_CONST_VALUES_DIR="$INTENTS_DIR"
    SWIFT_FLAGS=(-Xlinker -platform_version -Xlinker macos -Xlinker "$MIN_MACOS" -Xlinker "$SDK_VERSION")
    if [ -n "$LIVE_FLAG" ]; then SWIFT_FLAGS+=(-Xswiftc "$LIVE_FLAG"); fi
    swift build -c release "${SWIFT_FLAGS[@]}"
    BIN_DIR="$(swift build -c release "${SWIFT_FLAGS[@]}" --show-bin-path)"
fi

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN_DIR/FoldSync" "$APP/Contents/MacOS/FoldSync"
# App icon (Dock, Finder, and the large icon on every notification). Drawn by scripts/make-icons.py from Resources/*-icon.png.
cp Resources/FoldSync.icns "$APP/Contents/Resources/FoldSync.icns"

# App Intents (Siri, Shortcuts, Spotlight): Metadata.appintents from the build's constant values. Needs full
# Xcode for appintentsmetadataprocessor; without it the app works, just without those actions.
if [ -n "${INTENTS_DIR:-}" ] && [ -s "$INTENTS_DIR/FoldSync.swiftconstvalues" ] \
    && xcrun --find appintentsmetadataprocessor >/dev/null 2>&1; then
    find "$(pwd)/Sources/FoldSync" -name '*.swift' | sort > "$INTENTS_DIR/sources"
    echo "$INTENTS_DIR/FoldSync.swiftconstvalues" > "$INTENTS_DIR/constvalues"
    xcrun appintentsmetadataprocessor --output "$APP/Contents/Resources" \
        --toolchain-dir "$(dirname "$(dirname "$(dirname "$(xcrun --find swiftc)")")")" \
        --module-name FoldSync --sdk-root "$SDK" \
        --xcode-version "$(xcodebuild -version | awk '/Build version/ { print $3 }')" \
        --platform-family macOS --deployment-target "$MIN_MACOS" --target-triple "$(uname -m)-apple-macos$MIN_MACOS" \
        --source-file-list "$INTENTS_DIR/sources" --swift-const-vals-list "$INTENTS_DIR/constvalues" --force --quiet-warnings
    if grep -q SendClipboardToFoldIntent "$APP/Contents/Resources/Metadata.appintents/extract.actionsdata"; then
        echo "Embedded App Intents metadata (Siri, Shortcuts, Spotlight)"
    else
        echo "warning: no App Intents metadata; Siri and Shortcuts won't see FoldSync's actions" >&2
    fi
else
    echo "warning: App Intents metadata skipped (needs full Xcode and the release build's constant values)" >&2
fi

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
    <string>Bridge</string>
    <key>CFBundleDisplayName</key>
    <string>Bridge</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>${VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${BUILD}</string>
    <key>LSMinimumSystemVersion</key>
    <string>${MIN_MACOS}</string>
    <key>LSUIElement</key>
    <true/>
    <key>NSSupportsLiveActivities</key>
    <true/>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSLocalNetworkUsageDescription</key>
    <string>Bridge streams screen sharing sessions with your paired phone over the local network.</string>
    <key>NSBluetoothAlwaysUsageDescription</key>
    <string>Bridge uses Bluetooth to sync your clipboard with your paired phone.</string>
    <key>NSMicrophoneUsageDescription</key>
    <string>Bridge sends your voice into phone calls when you turn on Use Mac mic in calls.</string>
    <key>NSLocalNetworkUsageDescription</key>
    <string>Bridge receives your phone's call audio over your local network when you turn on Hear calls on Mac.</string>
    <key>NSLocationUsageDescription</key>
    <string>Bridge needs Location to see Wi-Fi network names, so it can join your phone's hotspot when you turn on Hotspot.</string>
    <key>NSLocationWhenInUseUsageDescription</key>
    <string>Bridge needs Location to see Wi-Fi network names, so it can join your phone's hotspot when you turn on Hotspot.</string>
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
# Screen Recording, Accessibility and keychain grants are tied to the signature (see SIGN_ID above).

# Live Activities (protocol v7): a WidgetKit extension with the ActivityConfiguration. SwiftPM can't build
# an .appex, so compile it here. Only with a macOS 27.3+ SDK; without it the app falls back to the menu bar.
APPEX="$APP/Contents/PlugIns/FoldSyncLive.appex"
if [ "$LIVE" = 1 ]; then
    mkdir -p "$APPEX/Contents/MacOS"
    xcrun swiftc -sdk "$SDK" -target "$(uname -m)-apple-macos27.3" -O \
        -parse-as-library -application-extension -module-name FoldSyncLive -DFOLDSYNC_LIVE_ACTIVITIES \
        -Xlinker -e -Xlinker _NSExtensionMain \
        LiveExtension/FoldSyncLiveWidget.swift Sources/FoldSync/FoldLiveAttributes.swift \
        -framework WidgetKit -framework SwiftUI -framework ActivityKit \
        -o "$APPEX/Contents/MacOS/FoldSyncLive"
    cat > "$APPEX/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleExecutable</key>
    <string>FoldSyncLive</string>
    <key>CFBundleIdentifier</key>
    <string>${BUNDLE_ID}.live</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>FoldSyncLive</string>
    <key>CFBundleDisplayName</key>
    <string>Bridge</string>
    <key>CFBundlePackageType</key>
    <string>XPC!</string>
    <key>CFBundleShortVersionString</key>
    <string>${VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${BUILD}</string>
    <key>LSMinimumSystemVersion</key>
    <string>27.3</string>
    <key>NSExtension</key>
    <dict>
        <key>NSExtensionPointIdentifier</key>
        <string>com.apple.widgetkit-extension</string>
    </dict>
</dict>
</plist>
PLIST
    plutil -lint "$APPEX/Contents/Info.plist" >/dev/null
    ENT="$(mktemp -t foldsynclive).entitlements"
    cat > "$ENT" <<ENTS
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>com.apple.security.app-sandbox</key>
    <true/>
</dict>
</plist>
ENTS
    # Extension first (sandboxed, as WidgetKit requires), then the app without --deep so it keeps them.
    codesign --force --sign "$SIGN_ID" --entitlements "$ENT" "$APPEX"
    rm -f "$ENT"
else
    echo "macOS SDK has no usable ActivityKit: building without Live Activities (menu bar fallback)"
fi

# Communication notifications (mirrored notifications show the Fold app's icon large) need the
# com.apple.developer.usernotifications.communication entitlement, which macOS only honours with a
# provisioning profile from a paid Apple Developer Program team (personal teams are refused). Set
# FOLDSYNC_PROVISIONING_PROFILE to a macOS development profile for ${BUNDLE_ID} that includes it (and
# FOLDSYNC_SIGN_IDENTITY to a certificate in that profile). Without one the app is signed without
# entitlements and notifications show the Fold app's icon as a thumbnail instead.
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
# Control Centre controls (macOS 26): "Fold Hotspot" and "Use Fold as display", a WidgetKit extension
# (ControlExtension/) compiled here like the Live Activity one. It needs:
# - full Xcode, for appintentsmetadataprocessor: the system finds a control's App Intents in its output;
# - a signing certificate with a team: the hotspot's state is shared through the app group "<team>.foldsync",
#   which macOS allows without a provisioning profile only for the team that signed the app.
# Otherwise it is skipped; the shortcut route in README.md still works.
CONTROLS="$APP/Contents/PlugIns/FoldSyncControls.appex"
APP_GROUP=""
TEAM=""
if [ "$SIGN_ID" != "-" ]; then
    # The team is the certificate subject's OU. An identity may be given by name or by SHA-1.
    CERT_SHA="$(security find-identity -v -p codesigning | grep -F "$SIGN_ID" | awk 'NR == 1 { print $2 }')"
    TEAM="$(security find-certificate -a -Z -p | awk -v sha="$CERT_SHA" \
        '/^SHA-1 hash:/ { hit = ($3 == sha && !seen++) } hit && /BEGIN CERT/ { p = 1 } p { print } /END CERT/ { p = 0; hit = 0 }' \
        | openssl x509 -noout -subject -nameopt multiline 2>/dev/null | awk -F' = ' '/organizationalUnitName/ { print $2 }' || true)"
fi
if [ -z "$TEAM" ]; then
    echo "No team signing identity (FOLDSYNC_SIGN_IDENTITY): building without Control Centre controls"
elif [ "${SDK_VERSION%%.*}" -lt 26 ] || ! xcrun --find appintentsmetadataprocessor >/dev/null 2>&1; then
    echo "warning: the Control Centre controls need full Xcode 26 or later: skipped" >&2
else
    APP_GROUP="$TEAM.foldsync"
    CB="$(pwd)/build/controls"
    rm -rf "$CB"
    mkdir -p "$CB" "$CONTROLS/Contents/MacOS" "$CONTROLS/Contents/Resources"
    CONTROL_TARGET="$(uname -m)-apple-macos26.0"
    printf '%s\n' "$(pwd)/ControlExtension/FoldSyncControls.swift" "$(pwd)/Sources/FoldSync/HotspotControlState.swift" > "$CB/sources"
    # The protocols whose constant values the metadata processor wants extracted (what Xcode passes too).
    echo '["AppIntent","AppEntity","AppEnum","AppShortcutsProvider","AppIntentsPackage","EntityQuery","DynamicOptionsProvider","SetValueIntent","TransientAppEntity"]' > "$CB/protocols.json"
    xcrun swiftc -sdk "$SDK" -target "$CONTROL_TARGET" -O -whole-module-optimization \
        -parse-as-library -application-extension -module-name FoldSyncControls \
        -emit-const-values-path "$CB/FoldSyncControls.swiftconstvalues" \
        -Xfrontend -const-gather-protocols-file -Xfrontend "$CB/protocols.json" \
        -Xlinker -e -Xlinker _NSExtensionMain \
        "@$CB/sources" \
        -framework WidgetKit -framework SwiftUI -framework AppIntents -framework AppKit \
        -o "$CONTROLS/Contents/MacOS/FoldSyncControls"
    echo "$CB/FoldSyncControls.swiftconstvalues" > "$CB/constvalues"
    xcrun appintentsmetadataprocessor --output "$CONTROLS/Contents/Resources" \
        --toolchain-dir "$(dirname "$(dirname "$(dirname "$(xcrun --find swiftc)")")")" \
        --module-name FoldSyncControls --sdk-root "$SDK" \
        --xcode-version "$(xcodebuild -version | awk '/Build version/ { print $3 }')" \
        --platform-family macOS --deployment-target 26.0 --target-triple "$CONTROL_TARGET" \
        --source-file-list "$CB/sources" --swift-const-vals-list "$CB/constvalues" --force --quiet-warnings
    if ! grep -q SetFoldHotspotIntent "$CONTROLS/Contents/Resources/Metadata.appintents/extract.actionsdata"; then
        echo "error: no App Intents metadata for the Control Centre controls" >&2
        exit 1
    fi
    sed -e "s/@VERSION@/$VERSION/" -e "s/@BUILD@/$BUILD/" -e "s/@BUNDLE_ID@/$BUNDLE_ID.controls/" \
        -e "s/@APP_GROUP@/$APP_GROUP/" ControlExtension/Info.plist > "$CONTROLS/Contents/Info.plist"
    sed -e "s/@APP_GROUP@/$APP_GROUP/" ControlExtension/FoldSyncControls.entitlements > "$CB/entitlements"
    plutil -lint "$CONTROLS/Contents/Info.plist" "$CB/entitlements" >/dev/null
    codesign --force --sign "$SIGN_ID" --entitlements "$CB/entitlements" "$CONTROLS"

    # The app's side of the app group.
    plutil -insert FoldSyncAppGroup -string "$APP_GROUP" "$APP/Contents/Info.plist"
    if [ ${#ENT_ARGS[@]} -eq 0 ]; then
        ENT_FILE="build/FoldSync.entitlements"
        plutil -create xml1 "$ENT_FILE"
        ENT_ARGS=(--entitlements "$ENT_FILE")
    fi
    plutil -insert 'com\.apple\.security\.application-groups' -json "[\"$APP_GROUP\"]" "$ENT_FILE"
    echo "Embedded the Control Centre controls (Fold Hotspot, Use Fold as display)"
fi

codesign --force --sign "$SIGN_ID" ${ENT_ARGS[@]+"${ENT_ARGS[@]}"} "$APP"

# Fold Mirroring.app: "Use my phone" as its own Dock app, like iPhone Mirroring (Sources/FoldMirroring).
# A separate bundle so it has its own icon, can be kept in the Dock and is found in Launchpad and Spotlight.
# Keep it next to Bridge.app (both in /Applications).
PHONE_APP="build/Fold Mirroring.app"
rm -rf "$PHONE_APP"
mkdir -p "$PHONE_APP/Contents/MacOS" "$PHONE_APP/Contents/Resources"
cp "$BIN_DIR/FoldMirroring" "$PHONE_APP/Contents/MacOS/FoldMirroring"
cp Resources/FoldMirroring.icns "$PHONE_APP/Contents/Resources/FoldMirroring.icns"
cat > "$PHONE_APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleIconFile</key>
    <string>FoldMirroring</string>
    <key>CFBundleExecutable</key>
    <string>FoldMirroring</string>
    <key>CFBundleIdentifier</key>
    <string>${BUNDLE_ID}.mirroring</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>Fold Mirroring</string>
    <key>CFBundleDisplayName</key>
    <string>Fold Mirroring</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>${VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${BUILD}</string>
    <key>LSApplicationCategoryType</key>
    <string>public.app-category.utilities</string>
    <key>LSMinimumSystemVersion</key>
    <string>${MIN_MACOS}</string>
    <key>NSHighResolutionCapable</key>
    <true/>
</dict>
</plist>
PLIST
plutil -lint "$PHONE_APP/Contents/Info.plist" >/dev/null
codesign --force --sign "$SIGN_ID" "$PHONE_APP"

echo "Built $APP and $PHONE_APP"
echo "Run: open $APP (keep both apps side by side; drag Fold Mirroring to the Dock to use your phone from there)"
