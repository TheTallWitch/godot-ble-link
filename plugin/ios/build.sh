#!/usr/bin/env bash
# Build the physical-device static GDExtension, no signing or Apple account required.
set -euo pipefail
root="$(cd "$(dirname "$0")" && pwd)"
addon="$root/../../addons/ble_link/bin"
pin=7d69bf214ce5f4bd2a75ce9047f606bdd536e679
: "${GODOT_CPP_DIR:?Set GODOT_CPP_DIR to the godot-cpp checkout pinned in plugin/ios/README.md}"
GODOT_CPP_DIR="$(cd "$GODOT_CPP_DIR" && pwd)"
export GODOT_CPP_DIR
if [[ "$(git -C "$GODOT_CPP_DIR" rev-parse HEAD)" != "$pin" ]]; then
    echo "Expected godot-cpp $pin; obtain the pinned checkout before building." >&2
    exit 1
fi
cd "$root"
"${SCONS:-scons}" -j"${JOBS:-3}" platform=ios target=template_release arch=arm64 \
    api_version=4.6 build_profile="$root/build_profile.json" ios_min_version=15.0
mkdir -p "$addon"
xcrun libtool -static -o "$addon/libble_link_ios.a" \
    build/ble_ios.ios.template_release.arm64.o \
    "$GODOT_CPP_DIR/bin/libgodot-cpp.ios.template_release.arm64.a"
cp "$GODOT_CPP_DIR/LICENSE.md" "$addon/GODOT-CPP-LICENSE.md"
xcrun lipo -info "$addon/libble_link_ios.a"
xcrun nm -gU "$addon/libble_link_ios.a" | grep '_ble_link_ios_init$'
