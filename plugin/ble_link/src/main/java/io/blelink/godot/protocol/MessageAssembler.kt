package io.blelink.godot

import java.io.ByteArrayOutputStream

internal class MessageAssembler {
    private var expected = 0
    private var greetingDone = false
    private var dataStarted = false
    private var partialHello = false
    private var buffer = ByteArrayOutputStream()
    var partial = false
        private set
    fun reset() { expected = 0; greetingDone = false; dataStarted = false; partialHello = false; buffer = ByteArrayOutputStream(); partial = false }
    /** Throws on malformed, repeated, skipped, out-of-order or oversized frames. */
    fun accept(frame: ByteArray, secure: Boolean = false): FrameCodec.Message? {
        require(frame.size in FrameCodec.HEADER..512 && FrameCodec.sequence(frame) == expected) { "bad_sequence_or_size" }
        val kind = frame[0]
        require(kind in FrameCodec.HELLO_MORE..FrameCodec.DATA_END) { "bad_kind" }
        val hello = FrameCodec.isHello(kind)
        require(!secure || expected >= 0) { "secure_sequence_exhausted" }
        require(if (secure) (if (hello) !dataStarted else greetingDone) else hello != greetingDone) { "bad_phase" }
        require(!partial || hello == partialHello) { "bad_fragment_phase" }
        partialHello = hello
        if (!hello) dataStarted = true
        val size = frame.size - FrameCodec.HEADER
        require(FrameCodec.isEnd(kind) || size > 0) { "empty_fragment" }
        require(buffer.size() + size <= if (hello) (if (secure) SessionSecurity.HELLO_LIMIT else FrameCodec.MAX_INFO) else FrameCodec.MAX_MESSAGE + (if (secure) SessionSecurity.OVERHEAD else 0)) { "message_too_large" }
        expected++
        buffer.write(frame, FrameCodec.HEADER, size)
        partial = !FrameCodec.isEnd(kind)
        if (partial) return null
        val data = buffer.toByteArray()
        buffer = ByteArrayOutputStream()
        if (hello) greetingDone = true
        return FrameCodec.Message(hello, data, FrameCodec.sequence(frame))
    }
}
