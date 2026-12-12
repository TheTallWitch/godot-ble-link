package io.blelink.godot

import java.util.UUID

internal const val MODE_AUTO = 0
internal const val MODE_HOST = 1
internal const val MODE_JOIN = 2

internal const val ROLE_NONE = 0
internal const val ROLE_HOST = 1
internal const val ROLE_CLIENT = 2

internal const val COMPANY_ID = 0xFFFF
internal const val PROTOCOL: Byte = FrameCodec.VERSION
internal const val MAX_INFO = FrameCodec.MAX_INFO
internal const val MAX_MESSAGE = FrameCodec.MAX_MESSAGE

internal const val MAX_QUEUED_BYTES = 2 * MAX_MESSAGE
internal const val MAX_QUEUED_MESSAGES = 128
internal const val MAX_EVENTS = 256
internal const val MAX_CALLBACKS = 256
internal const val MAX_GATT_CANDIDATES = 4
internal const val FRAME_TIMEOUT_MS = 8000L
internal const val ASSEMBLY_TIMEOUT_MS = 15000L
internal const val ACK_TIMEOUT_MS = 20000L
internal const val MAX_SEND_ATTEMPTS = 8

internal const val REQ_PERMISSIONS = 0x424C
internal const val REQ_ENABLE = 0x424D

internal const val AUTO_SETTLE_MS = 1200L
internal const val PEER_STALE_MS = 6000L
internal const val PEER_REPORT_MS = 1000L
internal const val CONNECT_TIMEOUT_MS = 12000L
internal const val CONNECT_ATTEMPTS = 3

internal val RX_UUID: UUID = UUID.fromString("b8dd9e39-79f9-4cab-b6ba-144f70a5a771")
internal val TX_UUID: UUID = UUID.fromString("01394e5c-975d-4cc5-9cb8-0e77fb85f8b4")
internal val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
