package io.blelink.godot

import android.os.Handler

internal class HandlerScheduler(private val handler: Handler) : Scheduler {
    override fun schedule(task: Runnable, delayMs: Long) { handler.postDelayed(task, delayMs) }
    override fun cancel(task: Runnable) { handler.removeCallbacks(task) }
}
