package com.supercut.app.export

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * Lets long-lived code (an export running in the ViewModel) ask the user a question that
 * only an Activity can show, such as the system "allow SuperCut to modify this video?" prompt.
 *
 * The gate outlives any one Activity: each Activity [attach]es its launcher on create and
 * [detach]es it on destroy, and passes results back through [onResult]. A request made while
 * the Activity is being recreated waits for the next one, and a result delivered to the new
 * Activity still reaches the request that asked for it.
 *
 * All calls are expected on the main thread. Pure Kotlin, so it is JVM-testable.
 */
class ConsentGate<R : Any> {

    private val launcher = MutableStateFlow<((R) -> Unit)?>(null)
    private var pending: CompletableDeferred<Boolean>? = null

    fun attach(launch: (R) -> Unit) {
        launcher.value = launch
    }

    fun detach(launch: (R) -> Unit) {
        launcher.compareAndSet(launch, null)
    }

    fun onResult(granted: Boolean) {
        pending?.complete(granted)
        pending = null
    }

    /** Shows [request] and suspends until the user answers. False if it couldn't be shown. */
    suspend fun request(request: R): Boolean {
        pending?.complete(false)
        val answer = CompletableDeferred<Boolean>()
        pending = answer
        try {
            val launch = launcher.filterNotNull().first()
            try {
                launch(request)
            } catch (_: Exception) {
                return false
            }
            return answer.await()
        } finally {
            if (pending === answer) pending = null
        }
    }
}
