# Security policy and threat model (experimental)

Open Mode (`start`) is an unauthenticated proximity transport. Its UUID, sequence numbers and ACKs are not cryptographic proofs. Desktop TCP emulation is Open Mode only and may be accessible to other local processes.

Secure Mode (`start_secure`) is Android-only and opt-in. It uses a private, random 32-byte pre-shared key (PSK), fresh 32-byte nonces from SecureRandom on each connection attempt, a transcript-bound four-message mutual authentication handshake, HKDF-SHA256, AES-256-GCM and separate directional ACK authentication keys. An accepted secure start never falls back to Open Mode. Invalid proofs, counters, ciphertext or ACK tags terminate the session. The application receives plaintext only after validation; ACKs confirm remote transport admission, not execution or persistence.

## Provisioning and limitations

- The game must generate and provision the same high-entropy PSK privately to both intended peers. A short PIN, passphrase or key embedded in a public game is not suitable. This protocol is not a PAKE and captured handshake proofs allow offline guessing of low-entropy keys. No built-in key exchange, storage or distribution is provided.
- Anyone holding the PSK can act as either peer. The protocol authenticates key possession, not an account or physical device. Proximity, advertised names and RSSI do not establish identity. Use per-room/per-pair keys and replace compromised keys.
- Discovery, addresses, traffic sizes/timing, handshake metadata and service UUID remain visible; only application data is encrypted. A nearby attacker can still disrupt service, claim the radio connection, relay frames or prevent discovery. There is no distance bounding or DoS immunity.
- No forward secrecy: disclosure of the PSK may expose recorded sessions. There is no PIN mode, certificate infrastructure or recovery mechanism. Do not use this experimental transport for credentials, personal information, financial transactions or other high-risk data.
- Internal key byte arrays are overwritten on reset/close (best effort). JVM/provider copies, caller-owned GDScript arrays and immutable temporary data cannot be guaranteed erased. Do not log keys or plaintext. Application-level message validation and RPC authority are still necessary.
- The secure handshake is a project-specific composition of standard cryptographic primitives, not a standardized or independently audited secure channel. Its source and protocol need independent review and real Android/Godot qualification before a stable security claim. See [SECURE-PROTOCOL.md](SECURE-PROTOCOL.md) and the qualification scope in [README.md](README.md#demo-and-device-testing).

Until a repository maintainer publishes a vulnerability reporting contact, do not submit exploit details to a public issue tracker.
