# iOS Open Mode transport (experimental)

The Objective-C++ adapter uses CoreBluetooth and a Godot GDExtension compiled against the 4.6 API (also intended for the project's 4.7 editor/runtime). It uses the same service/characteristic UUIDs, Open Mode v2 frames, and Godot event dictionaries as Android. No custom Godot engine build is required.

## Build the addon library on macOS

Install Xcode with iOS support, Python and SCons 4.9.1. The prebuilt physical-device library in the addon is generated from these sources. The binding is MIT-licensed; see the bundled GODOT-CPP-LICENSE.md.

```sh
binding_dir="$(mktemp -d)/godot-cpp"
git clone https://github.com/godotengine/godot-cpp.git "$binding_dir"
git -C "$binding_dir" checkout 7d69bf214ce5f4bd2a75ce9047f606bdd536e679
GODOT_CPP_DIR="$binding_dir" bash plugin/ios/build.sh
bash tests/run_ios_protocol_tests.sh
```

Keep the dependency checkout outside the Godot project. The minimal build profile keeps the static archive small. The addon exports the arm64 device archive and a runtime descriptor only in iOS builds; Android and desktop do not attempt to load it.

## Export and test
1. Enable the BLE Link editor plugin; install matching Godot iOS export templates.
2. Select the provided **iOS** preset. Set your own bundle identifier and Apple development team ID (in Godot or the generated Xcode project); configure signing in Xcode. For source inspection use Project Files Only.
3. Build and install on two physical iPhones/iPads (iOS/iPadOS 15+). CoreBluetooth radio behavior cannot be validated in Simulator. Allow Bluetooth permission, keep both apps active, use the same unique service UUID.
4. First verify explicit HOST/JOIN, then AUTO. For mixed-device testing with the existing Android RC1 AAR, use Android HOST and iOS JOIN. Reciprocal Android discovery requires a separately rebuilt Android AAR. Do not use an iOS device for Secure Mode.

CoreBluetooth allows only service UUIDs and the local name when advertising. iOS therefore publishes a versioned short election token in the local name, not the user info; the full info still arrives in the normal greeting. Apple may omit/truncate local names, so iOS AUTO depends on the name being delivered. Use explicit iOS JOIN with an Android HOST or another iOS host if discovery is unreliable. iOS JOIN may show “Nearby player” until the greeting. No background transport, forced peripheral-side disconnect, Secure Mode, Simulator radio, or App Store qualification is claimed.

CoreBluetooth's peripheral API exposes indication queue admission, not a radio-delivery callback. The wire ACK still gates the message reservation; a failed/ambiguous transfer ends the session rather than replaying. Foreground-only lifecycle deliberately closes active sessions when the app goes to background. Remote peripheral-side departure is observed through unsubscribe, service invalidation or transport error/timeout; its timing needs device qualification.
