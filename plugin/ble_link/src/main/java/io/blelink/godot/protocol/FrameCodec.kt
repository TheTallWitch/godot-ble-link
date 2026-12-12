package io.blelink.godot


/** Pure, session-scoped wire protocol. No Android dependencies. */
internal object FrameCodec {
    const val VERSION: Byte = 2
    const val MAX_INFO = 22
    const val MAX_MESSAGE = 1 shl 20
    const val HEADER = 5
    const val HELLO_MORE: Byte = 1
    const val HELLO_END: Byte = 2
    const val DATA_MORE: Byte = 3
    const val DATA_END: Byte = 4
    const val ACK: Byte = 5

    fun isHello(kind: Byte) = kind == HELLO_MORE || kind == HELLO_END
    fun isEnd(kind: Byte) = kind == HELLO_END || kind == DATA_END
    fun firstHello(frame: ByteArray) = frame.size >= HEADER && isHello(frame[0]) && sequence(frame) == 0
    fun sequence(frame: ByteArray): Int = (1..4).fold(0) { n, i -> (n shl 8) or (frame[i].toInt() and 255) }

    fun ack(id: Int): ByteArray = ByteArray(HEADER).apply {
        this[0] = ACK
        for (i in 1..4) this[i] = (id ushr ((4-i)*8)).toByte()
    }

    fun frameLimit(mtu: Int) = minOf(mtu.coerceIn(23, 517) - 3, 512)

    class Encoder {
        private var seq = 0
        fun reset() { seq = 0 }
        /** A cursor retains only the payload; each call allocates a single frame. */
        inner class Cursor(private val message: ByteArray, private val hello: Boolean, private val secure: Boolean) {
            private var offset = 0
            var done = false
                private set
            init { require(message.size <= if (hello) (if (secure) SessionSecurity.HELLO_LIMIT else MAX_INFO) else MAX_MESSAGE + (if (secure) SessionSecurity.OVERHEAD else 0)) }
            fun next(mtu: Int): ByteArray {
                check(!done)
                require(!secure || seq >= 0) { "secure_sequence_exhausted" }
                val count = minOf(frameLimit(mtu) - HEADER, message.size - offset)
                done = offset + count == message.size
                val frame = ByteArray(HEADER + count)
                frame[0] = if (hello) { if (done) HELLO_END else HELLO_MORE } else { if (done) DATA_END else DATA_MORE }
                for (i in 1..4) frame[i] = (seq ushr ((4-i)*8)).toByte()
                seq++
                message.copyInto(frame, HEADER, offset, offset + count)
                offset += count
                return frame
            }
        }
        fun cursor(message: ByteArray, hello: Boolean, secure: Boolean = false) = Cursor(message, hello, secure)
        // Convenience for protocol fixtures; production uses the incremental cursor.
        fun frames(message: ByteArray, hello: Boolean, mtu: Int): List<ByteArray> {
            val cursor = cursor(message, hello)
            return buildList { while (!cursor.done) add(cursor.next(mtu)) }
        }
    }

    data class Message(val hello: Boolean, val data: ByteArray, val id: Int)
    class Decoder {
        private val assembler = MessageAssembler()
        val partial get() = assembler.partial
        fun reset() = assembler.reset()
        fun accept(frame: ByteArray) = assembler.accept(frame)
    }
}
