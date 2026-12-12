# BLE Link

**0.1.0 — RC1** · Godot 4.7 · Android · MIT

> Repository setup is in progress. The complete RC1 source, prebuilt AAR and release assets are not yet uploaded.

Connect two Android phones over Bluetooth Low Energy without pairing, Wi-Fi, internet or a server. Send ordered whole messages, or use Godot RPCs through `BleMultiplayerPeer`. Desktop TCP emulation lets you develop with two instances on one computer.

## Features

- Two-device Android BLE transport with AUTO, HOST and JOIN modes.
- Ordered whole-message delivery, bounded queues, fragmentation and acknowledgments.
- Godot MultiplayerPeer adapter and desktop TCP emulation.
- Experimental optional pre-shared-key Secure Mode (Android only).

Android 7.0 / API 24 or newer is required. At least one phone must support BLE advertising/peripheral mode. iOS and native desktop Bluetooth are not implemented.

## Qualification

RC1 smoke checks were reported on OnePlus 10T (Android 15) and Galaxy A30 (Android 11). The standalone Kotlin suite passed 77 tests during publication preparation. BLE suits turn-based/event-driven play; do not assume per-frame action-game bandwidth.

This is a release candidate, not a stable release. The full device matrix, independent security review and production Bluetooth SIG identifier compliance remain outstanding.

## License

MIT.
