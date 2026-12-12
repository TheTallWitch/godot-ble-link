package io.blelink.godot

/** Owner supplies synchronization. Two reserved slots guarantee terminal events without
 * evicting messages that were already admitted and may have been acknowledged. */
internal class SessionEventQueue {
    private data class Event(val value: Map<String, Any>, val bytes: Int)
    private val queue = ArrayDeque<Event>()
    private var bytes = 0
    fun offer(value: Map<String, Any>, terminal: Boolean = false): Boolean {
        val size = value.values.sumOf { if (it is ByteArray) it.size else 0 }
        if (queue.size >= (if (terminal) MAX_EVENTS else MAX_EVENTS - 2) || size > MAX_QUEUED_BYTES - bytes) return false
        queue.add(Event(value, size)); bytes += size
        return true
    }
    fun poll(): Map<String, Any>? {
        val event = queue.removeFirstOrNull() ?: return null
        bytes -= event.bytes
        return event.value
    }
    fun clear() { queue.clear(); bytes = 0 }
}
