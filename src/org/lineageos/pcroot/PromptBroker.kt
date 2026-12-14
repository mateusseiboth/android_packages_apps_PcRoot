package org.lineageos.pcroot

import android.content.Context
import android.content.Intent
import android.os.UserHandle
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.lineageos.pcroot.core.Choice
import org.lineageos.pcroot.core.PromptRequest
import org.lineageos.pcroot.core.findGrantToRemember
import org.lineageos.pcroot.core.Grant

/**
 * Turns the daemon's question into a prompt on screen and waits for the person. One question per app at a
 * time: a second request of the same app waits, then finds the decision the first one stored.
 */
object PromptBroker {
    private const val WAIT_SECONDS = 40L

    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableFuture<Choice>>()
    private val appLocks = ConcurrentHashMap<Int, Any>()

    fun ask(context: Context, store: RootStore, request: PromptRequest): Choice {
        val lock = appLocks.getOrPut(request.uid) { Any() }
        return synchronized(lock) {
            store.findGrant(request.uid)?.let(::findChoice) ?: askPerson(context, store, request)
        }
    }

    /** Called by the prompt when the person picked. */
    fun complete(id: Int, choice: Choice) {
        pending[id]?.complete(choice)
    }

    fun isPending(id: Int): Boolean = pending.containsKey(id)

    private val CHOICES_BY_GRANT = mapOf(Grant.ALLOW to Choice.ALLOW_ONCE, Grant.DENY to Choice.DENY_ONCE)

    private fun findChoice(grant: Grant): Choice = CHOICES_BY_GRANT.getValue(grant)

    private fun askPerson(context: Context, store: RootStore, request: PromptRequest): Choice {
        val id = nextId.getAndIncrement()
        val future = CompletableFuture<Choice>()
        pending[id] = future
        // On the screen of the person using the PC: with a headless system user this process runs in user 0,
        // which has no screen, and a prompt started there was never seen (issue #78).
        context.startActivityAsUser(buildIntent(context, id, request), UserHandle.CURRENT)
        val choice = waitFor(future)
        pending.remove(id)
        findGrantToRemember(choice)?.let {
            store.setGrant(request.uid, it, CallerPackages.find(context, request.uid).firstOrNull())
        }
        return choice
    }

    private fun waitFor(future: CompletableFuture<Choice>): Choice =
        try {
            future.get(WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            Choice.DENY_ONCE
        }

    private fun buildIntent(context: Context, id: Int, request: PromptRequest) =
        Intent(context, PromptActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra(PromptActivity.EXTRA_ID, id)
            .putExtra(PromptActivity.EXTRA_UID, request.uid)
            .putExtra(PromptActivity.EXTRA_COMMAND, request.command)
}
