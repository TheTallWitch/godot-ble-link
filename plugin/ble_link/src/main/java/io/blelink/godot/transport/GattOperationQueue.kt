package io.blelink.godot

/** Serial frame queue. Control ACKs may pass queued data, never an in-flight frame. */
internal class GattOperationQueue {
    data class Frame(val data: ByteArray, val releaseBytes: Int = -1, val counter: Long = -1)
    private val frames = ArrayDeque<Frame>()
    var inFlight = false
        private set
    private var queuedAcks = 0
    fun append(frame: Frame) { frames.add(frame) }
    fun prioritizeAck(id: Int, preserveHead: Boolean = false, frame: ByteArray = FrameCodec.ack(id)): Boolean {
        if (queuedAcks >= MAX_QUEUED_MESSAGES) return false
        var index = if (inFlight || (preserveHead && frames.isNotEmpty())) 1 else 0
        while (index < frames.size && frames[index].data[0] == FrameCodec.ACK) index++
        frames.add(index, Frame(frame)); queuedAcks++
        return true
    }
    fun head(): Frame? = if (inFlight) null else frames.firstOrNull()
    fun submitted() { check(!inFlight && frames.isNotEmpty()); inFlight = true }
    fun complete(): Frame? {
        if (!inFlight) return null
        inFlight = false
        return frames.removeFirstOrNull()?.also { if (it.data[0] == FrameCodec.ACK) queuedAcks-- }
    }
    fun reset() { frames.clear(); inFlight = false; queuedAcks = 0 }
}
