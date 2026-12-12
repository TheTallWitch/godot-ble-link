# Secure Mode extension to BLE Link V2 — PSK/1 (experimental)

The service advertising layout and characteristic frame header are unchanged. The application explicitly selects Open or Secure Mode on each device. No wire negotiation or automatic downgrade exists; mixed modes fail. Secure mode uses the existing HELLO/DATA/ACK kinds with different payload constraints. HELLO may occur more than once, but never after DATA; the security state machine enforces exact message order and sizes. Every direction starts its frame sequence at zero; secure mode ends before signed 32-bit sequence wrap. ACK IDs do not advance frame sequence.

All byte concatenations below are unambiguous; integers are big-endian. `D` is ASCII `Godot-BLE-Link/PSK/1`; `L(name)` is `D || 0x00 || ASCII(name)`. `HMAC` is HMAC-SHA256. `PSK` is exactly 32 high-entropy bytes, supplied privately. Each nonce is 32 freshly generated random bytes. Info is 0–22 bytes and is public.

## Handshake

1. Client -> host: `C = 0x01 || clientNonce || clientInfo` (33–55 bytes).
2. Host -> client: `S || HMAC(proofKey, L("host-proof") || T)` where `S = 0x02 || hostNonce || hostInfo` (65–87 bytes total).
3. Client -> host: `0x03 || HMAC(proofKey, L("client-proof") || T)` (33 bytes).
4. Host -> client: `0x04 || HMAC(proofKey, L("host-confirm") || T)` (33 bytes).

The transcript `T = D || UUID_bytes_16 || u8(len(C)) || C || u8(len(S)) || S`. UUID bytes are its two big-endian 64-bit halves. `PRK = HKDF-Extract(SHA256(T), PSK)` and each 32-byte key is `HKDF-Expand(PRK, L(name), 32)`, equivalent to one HMAC expansion block. Names: `proof`, `host-data`, `client-data`, `host-ack`, `client-ack`. Comparisons use MessageDigest.isEqual. Host admits CONNECTED only after verifying the client proof and queuing its confirmation; the confirmation precedes its application data. Client admits CONNECTED only after verifying the confirmation. Any invalid phase or proof fails closed. The existing connection/handshake and assembly deadlines apply. A new attempt generates a new nonce; no resumption or fallback.

## Application data and ACK

Each direction has a separate AES key and monotonic 64-bit counter starting at zero. A data message is `counter_u64 || AES-256-GCM(key, nonce=0x00000000 || counter_u64, AAD=L("data"), plaintext)`, with a 16-byte authentication tag appended by the provider. Plaintext limit remains 1 MiB; wire limit is 1 MiB + 24 bytes. The receiver requires the exact next counter and verifies the tag before exposing plaintext or generating ACK. A counter is never reused with a given key. Counter exhaustion terminates. Frame segmentation and counters are independent; a modified segmentation may cause failure but is not trusted to establish message authenticity.

The secure ACK is `0x05 || finalFrameSequence_u32 || tag12`. `tag12` is the first 12 bytes of `HMAC(directionAckKey, L("ack") || ACK_header_5 || acceptedMessageCounter_u64)`. The counter is not transmitted again: it is retained with the sender's pending reservation. Thus the ACK binds the accepted counter, final frame sequence and direction to this session. At 17 bytes, the ACK fits the default 20-byte characteristic payload. A missing, unexpected, forged or duplicated ACK fails the session. ACKs are generated only after successful decryption and queue admission. Existing transport timeout, bounded retry, MTU and failure policies remain in force.

Frame queues retain their existing payload budget plus at most 24 bytes per queued encrypted message; transient cryptography buffers may require additional bounded memory. No plaintext or key is logged by this layer. See SECURITY.md for PSK requirements, public metadata, key erasure limits, lack of forward secrecy, and independent review requirements.
