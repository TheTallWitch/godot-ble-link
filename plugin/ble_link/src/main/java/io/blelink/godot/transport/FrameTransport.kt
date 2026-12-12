package io.blelink.godot

/** A single asynchronous frame submission; completion is delivered separately on the owner thread.
 * False means definitely not submitted; true means wait for a completion callback. */
internal fun interface FrameTransport { fun submit(frame: ByteArray): Boolean }

/** Timers must run serially with transport callbacks and must never run inline. */
internal interface Scheduler {
    fun schedule(task: Runnable, delayMs: Long)
    fun cancel(task: Runnable)
}
