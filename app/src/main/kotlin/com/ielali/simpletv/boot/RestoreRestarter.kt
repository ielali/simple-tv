package com.ielali.simpletv.boot

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * When Telly restarts itself for a staged restore (ADR-037): only while its screen [A] is in front,
 * so a viewer in the YouTube app (or anywhere else) is never pulled out of it and the page never goes
 * offline behind their back. The answer to "Replace" leaves first ([delayMs]); then, right before
 * asking for the restarted task and again right before ending the process, it checks that a restore is
 * still [pending] and the screen still [isResumed]. If either is no longer true, nothing more happens
 * and the restore waits for the next time Telly's screen is resumed.
 *
 * Pure apart from the [start] and [exit] it is given, so the decision is tested with virtual time.
 */
class RestoreRestarter<A : Any>(
    private val scope: CoroutineScope,
    private val pending: () -> Boolean,
    private val isResumed: (A) -> Boolean,
    private val start: (A) -> Unit,
    private val exit: () -> Unit,
    private val delayMs: Long = 800L,
) {
    private val running = AtomicBoolean(false)

    /** Set when this start could not finish a restore: restarting again would only loop. */
    @Volatile var blocked: Boolean = false

    /** Restarts for the staged restore if [screen] is in front; true when a restart is on its way. */
    fun request(screen: A): Boolean {
        if (blocked || !pending() || !isResumed(screen)) return false
        if (!running.compareAndSet(false, true)) return true
        scope.launch {
            try {
                delay(delayMs)
                if (!pending() || !isResumed(screen)) return@launch
                start(screen)
                if (!pending() || !isResumed(screen)) return@launch
                exit()
            } finally {
                running.set(false)
            }
        }
        return true
    }
}
